package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

/**
 * Tag Team Rolls: the options of a character ({@code GET /api/tag-team/options}), the team actions ({@code POST /api/tag-team}:
 * start, cancel, pick, hope, damageType, skipDamage, finish, end), the linking of the participants' posted rolls and damage rolls, and
 * the end of every team with the scene. The open teams are campaign state ({@link Campaign#getTagTeams}), saved with an action's sheet
 * changes and its chat messages ({@link TagTeamEvents}) in one store transaction, published as the map state key {@code tagTeams} and
 * reported to the DM's window ({@code Host.tagTeamsChanged}).
 *
 * <p>Locking: every operation holds the shared lock.
 */
final class TagTeamService extends SessionService {

    TagTeamService(ServerContext session) {
        super(session);
    }

    /** A refused request: its status and shared-text message. */
    static final class Refusal extends RuntimeException {
        final int status;

        Refusal(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    /** A way to initiate a Tag Team Roll: the standard way, or a {@code tagTeamWay} marker of an active source. */
    record Way(String id, String name, int hope, int partners, boolean sessionLimit, String pair, String sourceKey, String kind,
               String counter, int max, int used, String per) {
        boolean standard() {
            return TagTeamRules.STANDARD.equals(id);
        }
    }

    @Override
    void registerRoutes(Javalin app) {
        app.get("/api/tag-team/options", ctx -> sheets().withSheetOperation(ctx, this::handleOptions));
        app.post("/api/tag-team", ctx -> sheets().withSheetOperation(ctx, this::handleAction));
    }

    void handleOptions(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            ctx.header("Cache-Control", "no-store");
            try {
                Campaign.Actor actor = ownedActor(playerId, ctx.queryParam("actorId"));
                json(ctx, 200, options(actor, sheets().storedSheet(actor.getId())));
            } catch (Refusal e) {
                json(ctx, e.status, errorBody(e.getMessage()));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read the character sheet."));
            }
        }
    }

    void handleAction(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Tag Team Roll request is too large."));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new Refusal(400, TextCatalog.sharedText("tagTeam.error.action"));
                Campaign.Actor actor = ownedActor(playerId, request.path("actorId").asText(null));
                runAction(actor, request);
                json(ctx, 200, MAPPER.createObjectNode().put("ok", true));
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody(TextCatalog.sharedText("tagTeam.error.action")));
            } catch (Refusal e) {
                json(ctx, e.status, errorBody(e.getMessage()));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not save the Tag Team Roll. Reload before retrying."));
            }
        }
    }

    private void runAction(Campaign.Actor actor, JsonNode request) throws IOException {
        String action = request.path("action").asText("");
        if ("start".equals(action)) {
            start(actor, request);
            return;
        }
        ObjectNode team = team(request.path("teamId").asText(""));
        ObjectNode self = TagTeamRules.participant(team, actor.getId());
        if (self == null) throw new Refusal(403, TextCatalog.sharedText("tagTeam.error.participant"));
        switch (action) {
            case "cancel" -> cancel(actor, team);
            case "pick" -> pick(actor, team, request.path("pick").asText(""));
            case "hope" -> claimHope(team, self);
            case "damageType" -> damageType(team, request.path("damageType").asText(""));
            case "skipDamage" -> skipDamage(team, self);
            case "finish" -> finish(actor, team);
            case "end" -> end(actor, team);
            default -> throw new Refusal(400, TextCatalog.sharedText("tagTeam.error.action"));
        }
    }

    private Campaign.Actor ownedActor(String playerId, String actorId) {
        Campaign c = campaign();
        if (c == null) throw new IllegalArgumentException("No online session is running.");
        Campaign.Actor actor = actorId == null ? null : c.actor(actorId);
        if (actor == null || !playerId.equals(actor.getOwnerId()) || actor.isDisabled())
            throw new Refusal(403, TextCatalog.sharedText("tagTeam.error.owner"));
        return actor;
    }

    /** A copy of the open team {@code id} (changed copies replace it when saved). */
    private ObjectNode team(String id) {
        for (ObjectNode team : campaign().getTagTeams())
            if (id.equals(team.path("id").asText())) return team.deepCopy();
        throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.gone"));
    }

    private boolean busy(String actorId) {
        for (ObjectNode team : campaign().getTagTeams()) if (TagTeamRules.participant(team, actorId) != null) return true;
        return false;
    }

    private PassiveStatFold fold(ObjectNode sheet) {
        return CharacterSheetRules.lifecycleFold(sheet, campaign().getFear(), CharacterSheetRules.disabledActors(campaign()));
    }

    // ---- options ----

    private ObjectNode options(Campaign.Actor actor, ObjectNode sheet) throws IOException {
        PassiveStatFold fold = fold(sheet);
        ObjectNode out = MAPPER.createObjectNode().put("used", used(sheet)).put("max", maxUses(fold))
                .put("hope", SheetTrack.HOPE.marked(sheet));
        ArrayNode ways = out.putArray("ways");
        for (Way way : ways(sheet, fold)) {
            ObjectNode row = ways.addObject().put("id", way.id());
            if (way.name() != null) row.put("name", way.name());
            row.put("hope", way.hope()).put("partners", way.partners()).put("sessionLimit", way.sessionLimit());
            if (way.pair() != null) row.put("pair", way.pair());
            if (!way.standard()) row.put("usesLeft", Math.max(0, way.max() - way.used()));
        }
        ArrayNode partners = out.putArray("partners");
        for (Campaign.Actor other : campaign().getActors()) {
            if (other.getId().equals(actor.getId()) || other.isDisabled() || !sheets().hasPlayerSheet(other)) continue;
            PassiveStatFold partnerFold = fold(sheets().storedSheet(other.getId()));
            ObjectNode row = partners.addObject().put("actorId", other.getId());
            Integer partnerHope = partnerHope(partnerFold);
            if (partnerHope != null) row.put("partnerHope", partnerHope);
            ArrayNode pairs = row.putArray("pairs");
            pairs(partnerFold).forEach(pairs::add);
            row.put("busy", busy(other.getId()));
        }
        return out;
    }

    private static int used(JsonNode sheet) {
        return sheet.path("usage").path("tagTeam").path("used").asInt(0);
    }

    /** One Tag Team Roll per session, plus the active {@code tagTeamBonus.extraUses}. */
    private static int maxUses(PassiveStatFold fold) {
        int max = 1;
        for (PassiveStatFold.PassiveOperation operation : fold.activePassiveOperations("tagTeamBonus"))
            max += Math.max(0, operation.operation().path("extraUses").asInt(0));
        return max;
    }

    /** The smallest active {@code tagTeamBonus.partnerHope} of a partner, or null. */
    private static Integer partnerHope(PassiveStatFold fold) {
        Integer smallest = null;
        for (PassiveStatFold.PassiveOperation operation : fold.activePassiveOperations("tagTeamBonus")) {
            JsonNode value = operation.operation().path("partnerHope");
            if (value.isNumber() && (smallest == null || value.asInt() < smallest)) smallest = value.asInt();
        }
        return smallest;
    }

    /** The {@code pair} IDs of a character's active {@code tagTeamWay} markers. */
    private static Set<String> pairs(PassiveStatFold fold) {
        Set<String> pairs = new LinkedHashSet<>();
        for (PassiveStatFold.PassiveOperation operation : fold.activePassiveOperations("tagTeamWay"))
            if (operation.operation().path("pair").isTextual()) pairs.add(operation.operation().path("pair").asText());
        return pairs;
    }

    /** The standard way, then one way per active {@code tagTeamWay} marker whose counter the host can read. */
    private List<Way> ways(ObjectNode sheet, PassiveStatFold fold) {
        List<Way> ways = new ArrayList<>();
        ways.add(new Way(TagTeamRules.STANDARD, null, TagTeamRules.STANDARD_HOPE, 1, true, null, null, null, null, 0, 0, null));
        for (PassiveStatFold.PassiveOperation operation : fold.activePassiveOperations("tagTeamWay")) {
            JsonNode marker = operation.operation();
            String counter = marker.path("counter").asText("");
            JsonNode declaration = counterDeclaration(sheet, operation.source(), counter);
            if (declaration == null) continue;
            int used = counterRecord(sheet, operation.source()).path(counter).path("used").asInt(0);
            ways.add(new Way(operation.source() + ":" + operation.path(), operation.name(), marker.path("hope").asInt(),
                    marker.path("partners").asInt(1), marker.path("sessionLimit").asBoolean(true),
                    marker.path("pair").isTextual() ? marker.path("pair").asText() : null, operation.source(), operation.kind(),
                    counter, declaration.path("max").asInt(), used, declaration.path("per").asText("session")));
        }
        return ways;
    }

    /** The counter declaration {@code counter} (with a literal maximum) of the source row {@code key}, or null. */
    private static JsonNode counterDeclaration(ObjectNode sheet, String key, String counter) {
        ObjectNode row = AutomationBatch.findRow(sheet, key);
        if (row == null) return null;
        for (JsonNode rule : row.path("automation").path("rules"))
            for (JsonNode step : rule.path("steps"))
                if ("counter".equals(step.path("type").asText()) && counter.equals(step.path("id").asText()) && step.path("max").isNumber())
                    return step;
        return null;
    }

    /** The saved counters of a source's automation state (missing when it has none). */
    private static JsonNode counterRecord(JsonNode sheet, String key) {
        return sheet.path("automationState").path("sources").path(key).path("counters");
    }

    // ---- start and cancel ----

    private void start(Campaign.Actor actor, JsonNode request) throws IOException {
        if (busy(actor.getId())) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.busy", Map.of("name", actor.getName())));
        ObjectNode sheet = sheets().storedSheet(actor.getId());
        PassiveStatFold fold = fold(sheet);
        String wayId = request.path("way").asText(TagTeamRules.STANDARD);
        Way way = ways(sheet, fold).stream().filter(candidate -> candidate.id().equals(wayId)).findFirst()
                .orElseThrow(() -> new Refusal(400, TextCatalog.sharedText("tagTeam.error.way")));
        List<Campaign.Actor> partners = partners(actor, request.path("partners"), way);
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put(actor.getId(), sheet);
        for (Campaign.Actor partner : partners) {
            ObjectNode partnerSheet = sheets().storedSheet(partner.getId());
            if (way.pair() != null && !pairs(fold(partnerSheet)).contains(way.pair()))
                throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.pair", Map.of("name", partner.getName())));
            sheets.put(partner.getId(), partnerSheet);
        }
        if (way.sessionLimit() && used(sheet) >= maxUses(fold)) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.limit"));
        if (!way.standard() && way.used() >= way.max()) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.usesLeft"));
        Integer partnerHope = way.standard() ? partnerHope(fold(sheets.get(partners.getFirst().getId()))) : null;
        int cost = way.standard() ? (partnerHope != null ? partnerHope : TagTeamRules.STANDARD_HOPE) : way.hope();
        int hope = SheetTrack.HOPE.marked(sheet);
        if (hope < cost) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.hope", Map.of("amount", cost)));
        SheetTrack.HOPE.setMarked(sheet, hope - cost);
        if (way.sessionLimit()) {
            ObjectNode usage = sheet.withObject("/usage").withObject("/tagTeam");
            usage.put("used", usage.path("used").asInt(0) + 1).put("per", "session");
        }
        if (!way.standard()) changeCounter(sheet, way.sourceKey(), way.kind(), way.name(), way.counter(), way.per(), 1);
        ObjectNode team = newTeam(actor, way, cost, partners, sheets);
        commit(sheets, List.of(message(TagTeamEvents.start(team))), null, withTeam(team));
    }

    /** The partners a start names: distinct other active player characters, as many as the way takes, none in a team. */
    private List<Campaign.Actor> partners(Campaign.Actor actor, JsonNode ids, Way way) throws IOException {
        if (!ids.isArray() || ids.size() != way.partners())
            throw new Refusal(400, TextCatalog.sharedPlural("tagTeam.error.partners", way.partners(), Map.of("count", way.partners())));
        List<Campaign.Actor> partners = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode id : ids) {
            Campaign.Actor partner = id.isTextual() ? campaign().actor(id.asText()) : null;
            if (partner == null || partner.getId().equals(actor.getId()) || partner.isDisabled() || !seen.add(partner.getId())
                    || !sheets().hasPlayerSheet(partner))
                throw new Refusal(400, TextCatalog.sharedText("tagTeam.error.partner"));
            if (busy(partner.getId()))
                throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.busy", Map.of("name", partner.getName())));
            partners.add(partner);
        }
        return partners;
    }

    /** The new team; every participant (the initiator first) gets their Tag Team effect on their sheet in {@code sheets}. */
    private ObjectNode newTeam(Campaign.Actor initiator, Way way, int cost, List<Campaign.Actor> partners, Map<String, ObjectNode> sheets) {
        String id = TagTeamRules.newTeamId();
        ObjectNode team = MAPPER.createObjectNode().put("id", id).put("initiatorId", initiator.getId())
                .put("createdTs", System.currentTimeMillis());
        ObjectNode wayNode = team.putObject("way").put("id", way.id());
        if (way.name() != null) wayNode.put("name", way.name());
        team.put("hopeSpent", cost).put("countsLimit", way.sessionLimit());
        List<Campaign.Actor> everyone = new ArrayList<>();
        everyone.add(initiator);
        everyone.addAll(partners);
        ArrayNode participants = team.putArray("participants");
        for (int i = 0; i < everyone.size(); i++) {
            Campaign.Actor member = everyone.get(i);
            String effectId = TagTeamRules.effectId(id, i);
            List<String> others = everyone.stream().filter(other -> other != member).map(Campaign.Actor::getName).toList();
            sheets.get(member.getId()).withArray("effects").add(TagTeamRules.effect(effectId, initiator.getId(),
                    String.join(TextCatalog.sharedJoin("tagTeam.effect.namesJoin"), others)));
            participants.addObject().put("actorId", member.getId()).put("name", member.getName()).put("effectId", effectId)
                    .put("hopeClaimed", false);
        }
        return team;
    }

    /**
     * Changes a source's saved counter by {@code delta} uses (a start spends one, a cancel gives it back), creating the source's
     * automation state record when it has none; a counter back at zero uses is removed.
     */
    private static void changeCounter(ObjectNode sheet, String key, String kind, String name, String counter, String per, int delta) {
        ObjectNode state = sheet.path("automationState") instanceof ObjectNode existing ? existing
                : sheet.putObject("automationState").put("version", 1);
        ObjectNode sources = state.withObject("/sources");
        ObjectNode record = sources.path(key) instanceof ObjectNode existing ? existing : sources.putObject(key);
        if (record.path("legacy").asBoolean(false)) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.way"));
        if (!record.has("source")) record.putObject("source").put("kind", kind).put("name", name);
        ObjectNode counters = record.withObject("/counters");
        int used = Math.max(0, counters.path(counter).path("used").asInt(0) + delta);
        if (used == 0) counters.remove(counter);
        else counters.putObject(counter).put("used", used).put("per", per);
    }

    /**
     * Cancel (no roll yet): the initiator's Hope, session use and way counter come back, the effects end, the team is deleted and
     * the cancel is posted.
     */
    private void cancel(Campaign.Actor actor, ObjectNode team) throws IOException {
        if (TagTeamRules.anyRolled(team)) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.rolled"));
        Map<String, ObjectNode> sheets = participantSheets(team);
        Map<String, String> before = texts(sheets);
        ObjectNode initiator = sheets.get(team.path("initiatorId").asText());
        if (initiator != null) {
            SheetTrack.HOPE.setMarked(initiator, Math.min(SheetTrack.HOPE.slots(initiator),
                    SheetTrack.HOPE.marked(initiator) + team.path("hopeSpent").asInt()));
            if (team.path("countsLimit").asBoolean() && initiator.path("usage").path("tagTeam") instanceof ObjectNode usage) {
                int used = usage.path("used").asInt(0) - 1;
                if (used <= 0) ((ObjectNode) initiator.path("usage")).remove("tagTeam");
                else usage.put("used", used);
            }
            refundWay(initiator, team.path("way").path("id").asText(""));
        }
        removeEffects(team, sheets);
        commit(changedOnly(sheets, before), List.of(message(TagTeamEvents.cancel(team, actor.getId()))), null, withoutTeam(team));
    }

    /** Gives back the use of a way's counter (the marker at the way's step path in its source row). */
    private static void refundWay(ObjectNode sheet, String wayId) {
        String[] parts = TagTeamRules.wayParts(wayId);
        ObjectNode row = parts == null ? null : AutomationBatch.findRow(sheet, parts[0]);
        if (row == null) return;
        JsonNode marker = row.path("automation").at(parts[1]);
        String counter = marker.path("counter").asText("");
        JsonNode declaration = counterDeclaration(sheet, parts[0], counter);
        if (!"tagTeamWay".equals(marker.path("type").asText()) || declaration == null) return;
        if (counterRecord(sheet, parts[0]).path(counter).path("used").asInt(0) <= 0) return;
        changeCounter(sheet, parts[0], "item", row.path("name").asText(), counter, declaration.path("per").asText("session"), -1);
    }

    /** Drops the sheets an action left as they were ({@code before}: each sheet's text when it was read). */
    private static Map<String, ObjectNode> changedOnly(Map<String, ObjectNode> sheets, Map<String, String> before) {
        sheets.keySet().removeIf(id -> sheets.get(id).toString().equals(before.get(id)));
        return sheets;
    }

    private static Map<String, String> texts(Map<String, ObjectNode> sheets) {
        Map<String, String> texts = new LinkedHashMap<>();
        sheets.forEach((id, sheet) -> texts.put(id, sheet.toString()));
        return texts;
    }

    /** The saved sheets of the team's participants who are still active characters with a sheet. */
    private Map<String, ObjectNode> participantSheets(JsonNode team) throws IOException {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        for (JsonNode participant : team.path("participants")) {
            Campaign.Actor member = campaign().actor(participant.path("actorId").asText());
            if (member != null && !member.isDisabled() && sheets().hasPlayerSheet(member))
                sheets.put(member.getId(), sheets().storedSheet(member.getId()));
        }
        return sheets;
    }

    /** Removes each participant's leftover Tag Team effect from their sheet in {@code sheets}. */
    private static void removeEffects(JsonNode team, Map<String, ObjectNode> sheets) {
        for (JsonNode participant : team.path("participants")) {
            ObjectNode sheet = sheets.get(participant.path("actorId").asText());
            if (sheet == null || !(sheet.get("effects") instanceof ArrayNode effects)) continue;
            for (int i = effects.size() - 1; i >= 0; i--)
                if (participant.path("effectId").asText().equals(effects.get(i).path("id").asText())) effects.remove(i);
        }
    }

    // ---- pick, Hope, damage type, finish and end ----

    /**
     * Picks the roll that applies to everyone; with Fear the GM gains 1 Fear per participant. The pick's chat message is saved with
     * the Fear and the team in one store transaction.
     */
    private void pick(Campaign.Actor actor, ObjectNode team, String pick) throws IOException {
        if (!TagTeamRules.allRolled(team)) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.notRolled"));
        if (team.has("chosen")) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.picked"));
        ObjectNode chosen = TagTeamRules.participant(team, pick);
        if (chosen == null) throw new Refusal(400, TextCatalog.sharedText("tagTeam.error.pick"));
        JsonNode roll = chosen.path("roll");
        team.put("chosen", pick).put("chosenBy", actor.getId()).put("outcome", roll.path("outcome").asText());
        if (roll.has("success")) team.put("success", roll.path("success").asBoolean());
        Integer fear = null;
        if ("fear".equals(roll.path("outcome").asText())) {
            int before = campaign().getFear();
            fear = Math.min(Campaign.MAX_FEAR, before + team.path("participants").size());
            team.put("fearAdded", fear - before);
        }
        commit(Map.of(), List.of(message(TagTeamEvents.pick(team, actor.getId()))), fear, withTeam(team));
    }

    /** A participant gains their Hope of a Hope or critical result (a critical also clears 1 Stress). */
    private void claimHope(ObjectNode team, ObjectNode self) throws IOException {
        if (!team.has("chosen")) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.notPicked"));
        if (!TagTeamRules.givesHope(team)) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.noHope"));
        if (self.path("hopeClaimed").asBoolean()) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.claimed"));
        String actorId = self.path("actorId").asText();
        ObjectNode sheet = sheets().storedSheet(actorId);
        reward(team, sheet);
        self.put("hopeClaimed", true);
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put(actorId, sheet);
        commit(sheets, List.of(), null, withTeam(team));
    }

    /** The reward of the picked roll on one participant's sheet: 1 Hope, and on a critical 1 Stress cleared. */
    private static void reward(JsonNode team, ObjectNode sheet) {
        SheetTrack.HOPE.setMarked(sheet, Math.min(SheetTrack.HOPE.slots(sheet), SheetTrack.HOPE.marked(sheet) + 1));
        if ("crit".equals(team.path("outcome").asText()))
            SheetTrack.STRESS.setMarked(sheet, Math.max(0, SheetTrack.STRESS.marked(sheet) - 1));
    }

    private void damageType(ObjectNode team, String type) throws IOException {
        if (!"physical".equals(type) && !"magic".equals(type)) throw new Refusal(400, TextCatalog.sharedText("tagTeam.error.damageType"));
        team.put("damageType", type);
        commit(Map.of(), List.of(), null, withTeam(team));
    }

    /** A damaging participant of a picked team skips their damage roll (it counts as ready without damage). */
    private void skipDamage(ObjectNode team, ObjectNode self) throws IOException {
        if (!team.has("chosen")) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.notPicked"));
        if (!TagTeamRules.damaging(self) || self.has("damage") || self.path("damageSkipped").asBoolean())
            throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.skipDamage"));
        self.put("damageSkipped", true);
        commit(Map.of(), List.of(), null, withTeam(team));
    }

    /**
     * Finishes a picked team: every unclaimed Hope is gained, the leftover effects end and, when damage was linked, the damage is
     * posted (with the Hope the finish granted); a finish without damage posts nothing.
     */
    private void finish(Campaign.Actor actor, ObjectNode team) throws IOException {
        if (!team.has("chosen")) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.notPicked"));
        if (TagTeamRules.needsDamage(team) && !TagTeamRules.damageReady(team))
            throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.damage"));
        Map<String, ObjectNode> sheets = participantSheets(team);
        Map<String, String> before = texts(sheets);
        List<String> granted = new ArrayList<>();
        if (TagTeamRules.givesHope(team)) {
            for (JsonNode participant : team.path("participants")) {
                ObjectNode sheet = sheets.get(participant.path("actorId").asText());
                if (participant.path("hopeClaimed").asBoolean() || sheet == null) continue;
                reward(team, sheet);
                ((ObjectNode) participant).put("hopeClaimed", true);
                granted.add(participant.path("actorId").asText());
            }
        }
        removeEffects(team, sheets);
        List<ObjectNode> messages = TagTeamRules.anyDamage(team) ? List.of(message(TagTeamEvents.damage(team, actor.getId(), granted))) : List.of();
        commit(changedOnly(sheets, before), messages, null, withoutTeam(team));
    }

    /** Ends a team after a roll without a refund: the leftover effects end and the end is posted. */
    private void end(Campaign.Actor actor, ObjectNode team) throws IOException {
        if (!TagTeamRules.anyRolled(team)) throw new Refusal(409, TextCatalog.sharedText("tagTeam.error.noRoll"));
        Map<String, ObjectNode> sheets = participantSheets(team);
        Map<String, String> before = texts(sheets);
        removeEffects(team, sheets);
        commit(changedOnly(sheets, before), List.of(message(TagTeamEvents.end(team, actor.getId()))), null, withoutTeam(team));
    }

    /** The chat message of a team event: from the acting character's owner, with the character and the event's record. */
    private ObjectNode message(TagTeamEvents.Event event) {
        Campaign.Actor actor = campaign().actor(event.actorId());
        String ownerId = actor != null ? actor.getOwnerId() : null;
        String name = actor != null ? actor.getName() : TagTeamEvents.name(event.record().path("team"), event.actorId());
        ObjectNode message = chat().chatMessage(ownerId, name, null, event.text());
        message.put("actorId", event.actorId());
        message.set("tagTeamEvent", event.record());
        return message;
    }

    // ---- linking rolls ----

    /**
     * Links a just posted roll of {@code playerId}'s character: a Duality action roll with a participant's Tag Team option fills
     * that participant's empty roll slot, and a damage roll of a damaging participant whose picked team needs damage fills their
     * damage (unless they skipped it). Runs after the roll was posted; a failure to save is logged (the roll stands).
     */
    void afterRoll(String playerId, ObjectNode roll) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getTagTeams().isEmpty()) return;
            Campaign.Actor roller = c.actor(roll.path("actorId").asText(""));
            if (roller == null || !playerId.equals(roller.getOwnerId())) return;
            List<String> tags = TagTeamRules.tags(roll);
            String effectId = TagTeamRules.rollEffectId(roll);
            List<ObjectNode> next = copies();
            boolean changed = false;
            for (ObjectNode team : next) {
                ObjectNode participant = TagTeamRules.participant(team, roller.getId());
                if (participant == null) continue;
                if (effectId != null && effectId.equals(participant.path("effectId").asText()) && "duality".equals(roll.path("kind").asText())
                        && !tags.contains("reaction") && !tags.contains("damage") && !participant.has("roll") && !team.has("chosen")) {
                    participant.set("roll", TagTeamRules.rollSlot(roll, damaging(roller, roll)));
                    changed = true;
                } else if (tags.contains("damage") && TagTeamRules.needsDamage(team) && TagTeamRules.damaging(participant)
                        && !participant.has("damage") && !participant.path("damageSkipped").asBoolean()) {
                    ObjectNode damage = TagTeamRules.damageSlot(roll);
                    participant.set("damage", damage);
                    if (!team.has("damageType")) team.put("damageType", damage.path("type").asText());
                    changed = true;
                }
            }
            if (changed) saveLinked(next);
        }
    }

    /**
     * Whether a Tag Team roll deals damage on a success: an attack, or a roll naming a source of the roller (its source tags or roll
     * source, {@link TagTeamRules#sourceKeys}) whose v2 automation, or a spell of that card, has an after-roll rule reacting to the roll
     * with a {@code requestDamage} step. A source the host cannot read counts as not damaging.
     */
    private boolean damaging(Campaign.Actor roller, JsonNode roll) {
        if (TagTeamRules.tags(roll).contains("attack")) return true;
        ObjectNode sheet;
        try {
            sheet = sheets().storedSheet(roller.getId());
        } catch (IOException | RuntimeException e) {
            return false;
        }
        for (String key : TagTeamRules.sourceKeys(roll)) {
            try {
                JsonNode source = sheets().featureSource(sheet, key);
                if (requestsDamage(key, source, roll)) return true;
                if (key.startsWith("card:")) for (JsonNode spell : source.path("spells"))
                    if (requestsDamage(key + "/" + spell.path("name").asText(), spell, roll)) return true;
            } catch (RuntimeException e) {
                // A source the roller does not hold (or an unreadable catalog): not damaging.
            }
        }
        return false;
    }

    private boolean requestsDamage(String key, JsonNode source, JsonNode roll) {
        SourceAutomation automation = sheets().sourceAutomation(key, source.path("name").asText(""), source.path("automation"));
        return automation.isV2() && TagTeamRules.requestsDamageAfter(automation.raw(), roll);
    }

    /** A roll update of a linked roll before the pick refreshes its participant's slot (it stays damaging or not). */
    void rollUpdated(ObjectNode roll) {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getTagTeams().isEmpty()) return;
            List<ObjectNode> next = copies();
            boolean changed = false;
            for (ObjectNode team : next) {
                if (team.has("chosen")) continue;
                for (JsonNode participant : team.path("participants")) {
                    JsonNode slot = participant.path("roll");
                    if (slot.path("id").asLong(-1) != roll.path("id").asLong() || slot.path("ts").asLong(-1) != roll.path("ts").asLong()) continue;
                    ObjectNode refreshed = TagTeamRules.rollSlot(roll, slot.path("damaging").asBoolean());
                    if (!refreshed.equals(slot)) {
                        ((ObjectNode) participant).set("roll", refreshed);
                        changed = true;
                    }
                }
            }
            if (changed) saveLinked(next);
        }
    }

    private void saveLinked(List<ObjectNode> next) {
        try {
            commit(Map.of(), List.of(), null, next);
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Could not link a roll to its Tag Team Roll", e);
        }
    }

    /** Ends every open team (a new session or the end of a scene): no refund; their effects end with the scene. */
    void clearTeams() {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null || c.getTagTeams().isEmpty()) return;
            try {
                commit(Map.of(), List.of(), null, List.of());
            } catch (IOException | RuntimeException e) {
                LOG.log(Level.WARNING, "Could not clear the Tag Team Rolls", e);
            }
        }
    }

    // ---- saving ----

    private List<ObjectNode> copies() {
        List<ObjectNode> copies = new ArrayList<>();
        for (ObjectNode team : campaign().getTagTeams()) copies.add(team.deepCopy());
        return copies;
    }

    /** The open teams with {@code team} added or replacing the team of its ID. */
    private List<ObjectNode> withTeam(ObjectNode team) {
        List<ObjectNode> next = new ArrayList<>();
        boolean replaced = false;
        for (ObjectNode existing : campaign().getTagTeams()) {
            if (existing.path("id").asText().equals(team.path("id").asText())) {
                next.add(team);
                replaced = true;
            } else next.add(existing.deepCopy());
        }
        if (!replaced) next.add(team);
        return next;
    }

    private List<ObjectNode> withoutTeam(ObjectNode team) {
        List<ObjectNode> next = new ArrayList<>();
        for (ObjectNode existing : campaign().getTagTeams())
            if (!existing.path("id").asText().equals(team.path("id").asText())) next.add(existing.deepCopy());
        return next;
    }

    /**
     * Saves an action: the changed sheets, its new chat messages, the Fear (null: unchanged) and the open teams in one store
     * transaction; then sends the sheets, publishes the teams (and Fear) to every map and delivers the messages.
     */
    private void commit(Map<String, ObjectNode> sheets, List<ObjectNode> messages, Integer fear, List<ObjectNode> teams) throws IOException {
        Campaign c = campaign();
        for (ObjectNode sheet : sheets.values()) {
            dice().reconcileCapacity(sheet);
            DeathMoves.sync(sheet);
            sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
            if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > SheetStore.MAX_SHEET_BYTES)
                throw new IllegalArgumentException("The character sheet is too large.");
        }
        ArrayNode published = MAPPER.valueToTree(teams);
        store.saveSheetsAndTagTeams(c.getId(), sheets, messages, fear, published);
        c.setTagTeams(new ArrayList<>(teams));
        if (fear != null) c.setFear(fear);
        for (var entry : sheets.entrySet()) commits().sendFeatureState(c.actor(entry.getKey()), entry.getValue());
        maps().patchAllMaps(snapshot -> {
            snapshot.set("tagTeams", published.deepCopy());
            if (fear != null) snapshot.put("fear", fear);
        });
        if (fear != null) host.campaignChanged(c);
        host.tagTeamsChanged(published.deepCopy());
        for (ObjectNode message : messages) chat().deliver(message, null, false);
    }
}
