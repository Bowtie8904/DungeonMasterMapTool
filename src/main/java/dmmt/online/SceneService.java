package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.HostValues;
import dmmt.online.automation.SavedAutomationState;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The DM's table controls on sheets: ending a scene and starting a new session (refreshing per-period uses and effects),
 * and the custom DM effects applied to characters.
 *
 * <p>Locking: every operation holds the shared lock.
 */
final class SceneService extends SessionService {

    SceneService(ServerContext session) {
        super(session);
    }

    /** DM button: ends the current scene, refreshing per-scene uses and removing scene-duration effects. */
    String endScene() {
        synchronized (lock) {
            return resetPeriod(false);
        }
    }

    /** DM button: starts a new play session, ends the scene and clears or refills session resource pools. */
    String newSession() {
        synchronized (lock) {
            return resetPeriod(true);
        }
    }

    /**
     * DM button: the party rests and the GM gains Fear, 1d4 on a short rest and 1d4 plus the number of connected players on a
     * long rest. A player counts while connected with a game socket and owning no active testing character. The d4 is thrown
     * from the DM's seat when a page simulates the dice; the Fear is then gained once it stopped. The Fear is saved with the
     * chat announcement and shown on every map.
     *
     * @return an error message, or {@code null} when the roll was made or thrown
     */
    String restFear(boolean longRest) {
        synchronized (lock) {
            if (campaign() == null) return "No online session is running.";
            String[] problem = new String[1];
            diceThrows().throwFor(null, true, List.of(4), null, random -> {
                problem[0] = gainRestFear(longRest, 1 + random.nextInt(4));
                if (problem[0] != null) LOG.warn("Rest Fear: {}", problem[0]);
            });
            return problem[0];
        }
    }

    /** Gains the rest Fear of a rolled d4 and announces it. */
    private String gainRestFear(boolean longRest, int roll) {
        Campaign c = campaign();
        if (c == null) return "No online session is running.";
        try {
            int players = longRest ? restingPlayers(c) : 0;
            int gain = roll + players;
            int before = c.getFear();
            int after = Math.min(Campaign.MAX_FEAR, before + gain);
            List<String> lines = new ArrayList<>();
            lines.add(TextCatalog.sharedText("restFear.roll", Map.of("result", roll)));
            if (longRest) lines.add(TextCatalog.sharedPlural("restFear.players", players, Map.of("count", players)));
            lines.add(TextCatalog.sharedText("restFear.fear", Map.of("before", before, "after", after, "gain", gain)));
            if (before + gain > after) lines.add(TextCatalog.sharedText("restFear.capped",
                    Map.of("max", Campaign.MAX_FEAR, "lost", before + gain - after)));
            // The first line is the protocol marker (never shown), the second the subtitle, then the report lines.
            String text = (longRest ? "LONG REST\n" : "SHORT REST\n")
                    + TextCatalog.sharedText(longRest ? "restFear.subtitle.long" : "restFear.subtitle.short")
                    + lines.stream().map(line -> "\n• " + line).reduce("", String::concat);
            ObjectNode message = chat().chatMessage("dm", "DM", null, ChatService.clip(text));
            message.put("system", longRest ? "longRestFear" : "shortRestFear");
            store.saveFearReward(c.getId(), Map.of(), null, List.of(message), after);
            c.setFear(after);
            maps().patchAllMaps(snapshot -> snapshot.put("fear", after));
            host.campaignChanged(c);
            chat().deliver(message, null, false);
            return null;
        } catch (IOException | RuntimeException e) {
            return "Could not roll the rest Fear: " + e.getMessage();
        }
    }

    /** Connected players (by their game sockets) without an active testing character. */
    private int restingPlayers(Campaign c) {
        int count = 0;
        for (OnlineSessionServer.RosterEntry entry : players().roster()) {
            boolean testing = c.getActors().stream().anyMatch(actor -> entry.playerId().equals(actor.getOwnerId())
                    && !actor.isDisabled() && actor.isTestingCharacter());
            if (!testing) count++;
        }
        return count;
    }

    /** Apply a separate instance to each selected, saved character in one transaction. */
    void applyDmEffect(List<String> actorIds, JsonNode definition, boolean replace) throws IOException {
        synchronized (lock) {
            if (!server().isRunning()) throw new IllegalStateException("Start an online session first.");
            if (actorIds == null || actorIds.isEmpty()) throw new IllegalArgumentException("Select at least one character.");
            DmCustomEffects.create(definition);
            Map<String, ObjectNode> changed = new LinkedHashMap<>();
            for (String id : actorIds) {
                if (changed.containsKey(id)) throw new IllegalArgumentException("A character was selected more than once.");
                Campaign.Actor actor = campaign().actor(id);
                if (actor == null || actor.isDisabled() || !sheets().hasPlayerSheet(actor))
                    throw new IllegalArgumentException("A selected character is unavailable or has no saved sheet.");
                ObjectNode sheet = sheets().storedSheet(id);
                ObjectNode effect = DmCustomEffects.create(definition);
                ArrayNode effects = sheet.withArray("effects");
                if (replace) {
                    for (int i = effects.size() - 1; i >= 0; i--)
                        if (effects.get(i).path("dmManaged").asBoolean()
                                && effect.path("name").asText().equals(effects.get(i).path("name").asText()))
                            effects.remove(i);
                }
                effects.add(effect);
                changed.put(id, sheet);
            }
            commits().commitFeatureSheets(changed);
            for (var entry : changed.entrySet()) commits().sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
        }
    }

    ArrayNode dmEffects(String actorId) throws IOException {
        synchronized (lock) {
            if (!server().isRunning()) throw new IllegalStateException("Start an online session first.");
            Campaign.Actor actor = campaign().actor(actorId);
            if (actor == null || !sheets().hasPlayerSheet(actor)) throw new IllegalArgumentException("Character has no saved sheet.");
            ArrayNode result = MAPPER.createArrayNode();
            for (JsonNode effect : sheets().storedSheet(actorId).path("effects"))
                if (effect.path("dmManaged").asBoolean()) result.add(effect.deepCopy());
            return result;
        }
    }

    /**
     * The remaining uses of the character's DM effect, or null when it has no use limit or is gone: the use state of a v2 DM
     * effect ({@link DmCustomEffects#usesRemaining}).
     */
    Integer dmEffectUsesRemaining(String actorId, String effectId) throws IOException {
        synchronized (lock) {
            if (!server().isRunning()) throw new IllegalStateException("Start an online session first.");
            Campaign.Actor actor = campaign().actor(actorId);
            if (actor == null || !sheets().hasPlayerSheet(actor)) throw new IllegalArgumentException("Character has no saved sheet.");
            ObjectNode sheet = sheets().storedSheet(actorId);
            for (JsonNode effect : sheet.path("effects"))
                if (effect.path("dmManaged").asBoolean() && effectId.equals(effect.path("id").asText()))
                    return DmCustomEffects.usesRemaining(sheet, effect);
            return null;
        }
    }

    void removeDmEffect(String actorId, String effectId) throws IOException {
        synchronized (lock) {
            if (!server().isRunning()) throw new IllegalStateException("Start an online session first.");
            Campaign.Actor actor = campaign().actor(actorId);
            if (actor == null || !sheets().hasPlayerSheet(actor)) throw new IllegalArgumentException("Character has no saved sheet.");
            ObjectNode sheet = sheets().storedSheet(actorId);
            ArrayNode effects = sheet.withArray("effects");
            boolean found = false;
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                if (effect.path("dmManaged").asBoolean() && effectId.equals(effect.path("id").asText())) {
                    effects.remove(i);
                    found = true;
                }
            }
            if (!found) throw new IllegalArgumentException("This effect has already ended.");
            commits().commitFeatureSheets(Map.of(actorId, sheet));
            commits().sendFeatureState(actor, sheet);
        }
    }

    /**
     * Replaces the DM-managed effects of each character with the given instances (other effects keep their place), in one
     * transaction: the Effects window's "Remove from all" and Undo. Every instance must be DM-managed and have an id.
     */
    void setDmEffects(Map<String, ArrayNode> effectsByActor) throws IOException {
        synchronized (lock) {
            if (!server().isRunning()) throw new IllegalStateException("Start an online session first.");
            Map<String, ObjectNode> changed = new LinkedHashMap<>();
            for (var entry : effectsByActor.entrySet()) {
                Campaign.Actor actor = campaign().actor(entry.getKey());
                if (actor == null || !sheets().hasPlayerSheet(actor)) throw new IllegalArgumentException("Character has no saved sheet.");
                for (JsonNode effect : entry.getValue())
                    if (!effect.path("dmManaged").asBoolean() || !effect.path("id").isTextual())
                        throw new IllegalArgumentException("Only DM effects can be set here.");
                ObjectNode sheet = sheets().storedSheet(entry.getKey());
                ArrayNode effects = sheet.withArray("effects");
                for (int i = effects.size() - 1; i >= 0; i--)
                    if (effects.get(i).path("dmManaged").asBoolean()) effects.remove(i);
                for (JsonNode effect : entry.getValue()) effects.add(effect.deepCopy());
                changed.put(entry.getKey(), sheet);
            }
            if (changed.isEmpty()) return;
            commits().commitFeatureSheets(changed);
            for (var entry : changed.entrySet()) commits().sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
        }
    }

    private String resetPeriod(boolean session) {
        Campaign c = campaign();
        if (c == null) return "No online session is running.";
        Set<String> periods = session ? Set.of("scene", "session") : Set.of("scene");
        Map<String, ObjectNode> changed = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();
        try {
            for (Campaign.Actor actor : c.getActors()) {
                if (store.loadSheet(c.getId(), actor.getId()) == null) continue;
                ObjectNode sheet = sheets().storedSheet(actor.getId());
                String line = actor.isDisabled() ? endDisabledActorEffects(actor, sheet, periods)
                        : resetActor(c, actor, sheet, periods, session);
                if (line == null) continue;
                changed.put(actor.getId(), sheet);
                lines.add(line);
            }
            if (lines.isEmpty()) lines.add(TextCatalog.sharedText(session ? "period.none.session" : "period.none.scene"));
            String text = (session ? "NEW SESSION\n" + TextCatalog.sharedText("period.subtitle.session") : "SCENE ENDED\n" + TextCatalog.sharedText("period.subtitle.scene"))
                    + lines.stream().map(line -> "\n• " + line).reduce("", String::concat);
            ObjectNode message = chat().chatMessage("dm", "DM", null, ChatService.clip(text));
            message.put("system", session ? "newSession" : "sceneEnd");
            commits().commitFeatureSheets(changed, message, true);
            for (var entry : changed.entrySet()) commits().sendFeatureState(c.actor(entry.getKey()), entry.getValue());
            chat().deliver(message, null, false);
            // The Tag Team Rolls end with the scene (their effects last until its end); nothing is refunded.
            tagTeams().clearTeams();
            // So do the Group Action Rolls (the leader effect lasts until the end of the scene).
            groupActions().clearGroups();
            // And the open Reaction Roll.
            reactionRolls().clear();
            return null;
        } catch (IOException | RuntimeException e) {
            return "Could not reset " + (session ? "the session" : "the scene") + ": " + e.getMessage();
        }
    }

    /** Ends a disabled actor's DM effects that last for the period; returns its report line, or null when none ended. */
    private static String endDisabledActorEffects(Campaign.Actor actor, ObjectNode sheet, Set<String> periods) {
        if (!(sheet.get("effects") instanceof ArrayNode effects)) return null;
        List<String> ended = new ArrayList<>();
        for (int i = effects.size() - 1; i >= 0; i--) {
            JsonNode effect = effects.get(i);
            if (effect.path("dmManaged").asBoolean() && periods.contains(effect.path("until").asText())) {
                ended.add(effect.path("name").asText("Effect"));
                effects.remove(i);
            }
        }
        if (ended.isEmpty()) return null;
        return TextTemplates.otherActorLine(actor.getName(), TextCatalog.sharedText("period.ended",
                Map.of("effects", String.join(TextCatalog.sharedJoin("period.endedJoin"), new LinkedHashSet<>(ended)))));
    }

    /**
     * Resets an active actor's sheet for the period: refreshes its uses, ends its effects that last for the period and runs its
     * v2 period rules and resets. Returns its report line, or null when nothing changed.
     */
    private static String resetActor(Campaign c, Campaign.Actor actor, ObjectNode sheet, Set<String> periods, boolean session) {
        int uses = 0;
        if (sheet.get("usage") instanceof ObjectNode usage) {
            List<String> stale = new ArrayList<>();
            usage.fields().forEachRemaining(entry -> {
                if (periods.contains(entry.getValue().path("per").asText())) stale.add(entry.getKey());
            });
            stale.forEach(usage::remove);
            uses = stale.size();
        }
        // v2 sources keep their use counters in their saved automation state; each refreshes by the period it records.
        uses += SavedAutomationState.resetCounters(sheet, periods);
        List<String> ended = new ArrayList<>();
        if (sheet.get("effects") instanceof ArrayNode effects) {
            ArrayNode kept = MAPPER.createArrayNode();
            for (JsonNode effect : effects) {
                if (periods.contains(effect.path("until").asText())) ended.add(effect.path("name").asText("Effect"));
                else kept.add(effect);
            }
            if (!ended.isEmpty()) sheet.set("effects", kept);
        }
        List<String> v2Parts = runPeriodRules(c, sheet, periods, session);
        // Only v2 resources reset here, by their period (runPeriodRules).
        if (uses == 0 && ended.isEmpty() && v2Parts.isEmpty()) return null;
        List<String> parts = new ArrayList<>();
        // Texts.json period.*; the first line of the message is its protocol marker (never shown).
        String partsJoin = TextCatalog.sharedJoin("period.partsJoin");
        if (uses > 0) parts.add(TextCatalog.sharedPlural("period.usesRefreshed", uses, Map.of("count", uses)));
        if (!v2Parts.isEmpty()) parts.add(String.join(partsJoin, v2Parts));
        if (!ended.isEmpty()) parts.add(TextCatalog.sharedText("period.ended",
                Map.of("effects", String.join(TextCatalog.sharedJoin("period.endedJoin"), new LinkedHashSet<>(ended)))));
        return TextTemplates.otherActorLine(actor.getName(), String.join(partsJoin, parts));
    }

    /**
     * V2 sources run their {@code session.started} / {@code scene.ended} rules (a new session also ends the scene) before
     * their resources reset, since a rule reads the value the reset clears (Slayer Dice into Hope); then the v2 resources
     * reset by their period (a new session: scene and session, a scene end: scene). Returns the report parts.
     */
    private static List<String> runPeriodRules(Campaign c, ObjectNode sheet, Set<String> periods, boolean session) {
        List<String> v2Parts = new ArrayList<>();
        var disabledActors = CharacterSheetRules.disabledActors(c);
        // The resets are evaluated first: when one cannot be evaluated the event rules (a Hope gain from the pool the reset
        // clears) are skipped, so the next reset does not gain it again.
        var resets = CharacterSheetRules.lifecycleFold(sheet, c.getFear(), disabledActors).periodResets(periods);
        v2Parts.addAll(resets.problems());
        if (resets.problems().isEmpty()) {
            for (String event : session ? List.of("scene.ended", "session.started") : List.of("scene.ended")) {
                var run = CharacterSheetRules.lifecycleFold(sheet, c.getFear(), disabledActors).runHostEvent(sheet, event);
                v2Parts.addAll(run.lines());
                v2Parts.addAll(run.problems());
            }
        } else v2Parts.add(TextCatalog.sharedText(session ? "period.eventsSkipped.session" : "period.eventsSkipped.scene"));
        ObjectNode pools = resets.pools().isEmpty() ? null : sheet.withObject("/resources");
        for (var entry : resets.pools().entrySet()) {
            double value = entry.getValue();
            double before = pools.path(entry.getKey()).asDouble(0);
            if (value == Math.rint(value) && Math.abs(value) < Integer.MAX_VALUE) pools.put(entry.getKey(), (int) value);
            else pools.put(entry.getKey(), value);
            if (before != value) v2Parts.add(TextCatalog.sharedText("period.reset", Map.of("label", entry.getKey(),
                    "amount", HostValues.numberText(value))));
        }
        for (var entry : resets.resources().entrySet()) {
            var info = resets.sources().get(entry.getKey());
            if (!(sheet.get("automationState") instanceof ObjectNode state) || !(state.get("sources") instanceof ObjectNode sources)) continue;
            ObjectNode record = sources.get(entry.getKey()) instanceof ObjectNode existing ? existing : sources.putObject(entry.getKey());
            if (record.path("legacy").asBoolean(false)) continue;
            if (!record.has("source")) record.putObject("source").put("kind", info.get(0)).put("name", info.get(1));
            ObjectNode values = record.withObject("/resources");
            for (var value : entry.getValue().entrySet()) {
                double next = value.getValue();
                if (next == Math.rint(next) && Math.abs(next) < Integer.MAX_VALUE) values.put(value.getKey(), (int) next);
                else values.put(value.getKey(), next);
                v2Parts.add(TextCatalog.sharedText("period.reset", Map.of("label", value.getKey(),
                        "amount", HostValues.numberText(next))));
            }
        }
        return v2Parts;
    }
}
