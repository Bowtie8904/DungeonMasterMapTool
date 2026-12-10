package dmmt.online;

import dmmt.log.Log;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.RuleTexts;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.protocol.ServerMessage;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

/**
 * Dice: player rolls with their modifiers, notes and option dice, the DM's own rolls, roll identity and visibility,
 * the rolls posted this session, roll updates, invisibility roll references, reloading and the feature triggers a roll
 * fires on its roller's sheet.
 *
 * <p>Locking: {@link #invisibilityRolls} is guarded by the shared lock; {@link #sessionRolls} is a concurrent set and
 * {@link #diceRandom} is thread-safe. A player's roll is resolved, numbered and delivered under the lock.
 */
final class DiceService extends SessionService {
    // Used under the shared lock (roll handlers); java.util.Random is thread-safe anyway.
    final Random diceRandom = new Random();

    // Concurrent set.
    final Set<String> sessionRolls = ConcurrentHashMap.newKeySet();

    // Guarded by the shared lock (onRoll and completeRoll, which onRoll calls).
    private final Map<String, ObjectNode> invisibilityRolls = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ObjectNode> eldest) {
            return size() > 512;
        }
    };

    /** A duality roll's dice: the Hope die first, the Fear die second, then any other dice and modifiers. */
    static final String DUALITY_EXPRESSION = "^(?:2d12|1d(?:12|20)\\+1d(?:12|20))(?:[+-](?:\\d*d\\d+|\\d+))*$";

    private static final Pattern DICE_TERM =
            Pattern.compile("([+-]?)(\\d*d\\d+(?:kh\\d+)?)");

    DiceService(ServerContext session) {
        super(session);
    }

    /**
     * DM dice roll, public or whispered. A secret roll is shown to players with the dice but no numbers: the
     * message carries {@code secret:true}, zeroed dice and total, and an expression without modifiers. The real
     * values live in {@code secretReal}, which is persisted for the DM but never sent to a player.
     *
     * @return an error message, or {@code null} when the roll was made
     */
    String dmRoll(String expression, String toPlayerId, boolean secret) {
        return dmRoll(expression, toPlayerId, secret, null);
    }

    /**
     * {@link #dmRoll(String, String, boolean)} for an adversary statblock's damage roll ({@code damage} may be null). A secret
     * one stays masked but adds {@code takeDamage} (real total and damage type) for the players' "Take damage" button.
     */
    String dmRoll(String expression, String toPlayerId, boolean secret, AdversaryDamageRoll damage) {
        return dmRoll(expression, toPlayerId, secret, damage, null);
    }

    /**
     * {@link #dmRoll(String, String, boolean, AdversaryDamageRoll)}; {@code preset}: a dice preset roll (null: an ordinary
     * roll), whose dice print the preset's side texts and whose card is posted as {@code preset} (in {@code secretReal} for a
     * secret roll, so players never see it).
     */
    String dmRoll(String expression, String toPlayerId, boolean secret, AdversaryDamageRoll damage, DicePresets.Resolved preset) {
        DiceRoller.Result result;
        try {
            result = DiceRoller.roll(expression, config.maxDice(), diceRandom);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        String to = toPlayerId == null || toPlayerId.isEmpty() ? null : toPlayerId;
        if (to != null && channels().clients.values().stream().noneMatch(client -> to.equals(client.playerId))) {
            return "Whisper recipient is offline. Choose another recipient.";
        }
        PhysicalDice.Plan dmPlan = diceThrows().dmPlan(expression);
        PhysicalDice.Plan plan = dmPlan == null ? null : dmPlan.withFaces(preset == null ? null : preset.dieFaces());
        if (plan != null) {
            // Thrown on the tray: posted once a browser reported the faces (the host rolls them after the timeout).
            String throwId = DiceThrowService.newThrowId();
            diceThrows().startDmThrow(throwId, plan, to, secret,
                    faces -> postDmRoll(thrownDmDice(expression, plan, faces), to, secret, throwId, damage, preset));
            return null;
        }
        postDmRoll(result, to, secret, null, damage, preset);
        return null;
    }

    /** Posts a DM roll; {@code throwId} names the physical throw it came from (null: rolled instantly). */
    private void postDmRoll(DiceRoller.Result result, String to, boolean secret, String throwId, AdversaryDamageRoll damage,
                            DicePresets.Resolved preset) {
        long id;
        synchronized (lock) {
            id = ++chat().chatId;
        }
        long ts = System.currentTimeMillis();
        ObjectNode card = preset == null ? null : preset.card(result.rolls());
        ServerMessage.Roll roll = secret
                ? new ServerMessage.Roll(id, ts, "dm", "DM", null, to, chat().recipientName(to), true,
                        maskExpression(result.expression()), Collections.nCopies(result.rolls().size(), 0), 0,
                        new ServerMessage.Roll.SecretReal(result.expression(), result.rolls(), result.total(), card))
                : new ServerMessage.Roll(id, ts, "dm", "DM", null, to, chat().recipientName(to), null,
                        result.expression(), result.rolls(), result.total(), null);
        ObjectNode out = messageTree(roll);
        if (throwId != null) out.put("throwId", throwId);
        if (card != null && !secret) out.set("preset", card);
        // A secret roll stays a plain masked roll (its title and statblock text would tell players what it was); it carries
        // only what the players' "Take damage" button needs, which the card never shows.
        if (damage != null) {
            if (secret) addSecretTakeDamage(out, result.total(), damage.damageType());
            else addAdversaryDamage(out, damage);
        }
        chat().deliver(out, to);
    }

    /**
     * The "Take damage" values of a secret adversary damage roll (web: `RollMessage.takeDamage`): the real total and the damage
     * type. Players get them so the button can prefill their damage dialog; the masked card shows neither.
     */
    static void addSecretTakeDamage(ObjectNode out, int total, String damageType) {
        ObjectNode take = out.putObject("takeDamage");
        take.put("damage", total);
        if ("physical".equals(damageType) || "magic".equals(damageType)) take.put("damageType", damageType);
    }

    /** The card fields of an adversary damage roll (web: `RollMessage` label, source "damage", damageType, rollSource). */
    static void addAdversaryDamage(ObjectNode out, AdversaryDamageRoll damage) {
        String adversary = damage.adversary() == null ? "" : damage.adversary().strip();
        String attack = damage.attack() == null ? "" : damage.attack().strip();
        String label = adversary.isEmpty() ? attack : attack.isEmpty() ? adversary
                : TextCatalog.sharedText("chat.adversaryDamage.label", Map.of("adversary", adversary, "attack", attack));
        if (!label.isEmpty()) out.put("label", label);
        out.put("source", "damage");
        if ("physical".equals(damage.damageType()) || "magic".equals(damage.damageType())) out.put("damageType", damage.damageType());
        if (!adversary.isEmpty()) {
            ObjectNode source = out.putObject("rollSource");
            source.put("name", adversary);
            source.put("text", damage.sourceText() == null ? "" : damage.sourceText());
            source.put("source", TextCatalog.sharedText("chat.adversaryDamage.source"));
        }
    }

    /** Keeps only the dice terms of an expression, so a secret roll does not leak its modifiers. */
    static String maskExpression(String expression) {
        StringBuilder out = new StringBuilder();
        Matcher matcher = DICE_TERM.matcher(expression);
        while (matcher.find()) {
            if (out.isEmpty()) {
                out.append("-".equals(matcher.group(1)) ? "-" : "").append(matcher.group(2));
            } else {
                out.append("-".equals(matcher.group(1)) ? "-" : "+").append(matcher.group(2));
            }
        }
        return out.isEmpty() ? "?" : out.toString();
    }

    /**
     * A v2 after-roll rule reacts to a roll visible to its character's player, made by an active character
     * (`validateTrigger`); the rule's audience (self, ally or any) is checked against the roller by `AutomationBatch`.
     */
    void requireVisibleRoll(Campaign.Actor actor, ObjectNode roll) {
        String recipient = roll.path("toId").asText("");
        if (roll.path("secret").asBoolean() || !recipient.isEmpty()
                && !actor.getOwnerId().equals(recipient) && !actor.getOwnerId().equals(roll.path("fromId").asText()))
            throw new AutomationBatch.Rejection(403, "This roll is not visible to you.", actor.getId());
        Campaign.Actor rolled = campaign().actor(roll.path("actorId").asText(""));
        if (rolled == null) throw new AutomationBatch.Rejection(403, "This roll is not linked to a character.", actor.getId());
        if (rolled.isDisabled()) throw new AutomationBatch.Rejection(403, "This roll's actor is disabled.", actor.getId());
    }

    /**
     * The sheet-derived identity of a roll (`RollIdentity`): the one the host stored on the roll when it was posted, else
     * (a roll posted before this host version) derived now from the roller's stored sheet.
     */
    JsonNode rollIdentity(ObjectNode roll) throws IOException {
        if (roll.path("rollIdentity").isObject()) return roll.path("rollIdentity");
        Campaign.Actor rolled = campaign().actor(roll.path("actorId").asText(""));
        String stored = rolled == null ? null : store.loadSheet(campaign().getId(), rolled.getId());
        return stored == null ? MAPPER.createObjectNode() : RollIdentity.derive(sheets().hydrateSheet(rolled.getId(), stored), roll, CharacterSheetRules.disabledActors(campaign()), campaign().getFear());
    }

    ObjectNode findSessionRoll(JsonNode ref) throws IOException {
        long id = ref.path("id").asLong(-1);
        long ts = ref.path("ts").asLong(-1);
        if (id < 0 || ts < 0 || !sessionRolls.contains(rollKey(id, ts)))
            throw new IllegalArgumentException("That roll is no longer available for a feature reaction.");
        return findHistoryRoll(ref);
    }

    ObjectNode findHistoryRoll(JsonNode ref) throws IOException {
        long id = ref.path("id").asLong(-1);
        long ts = ref.path("ts").asLong(-1);
        Campaign c = campaign();
        if (c == null) throw new IllegalArgumentException("No online session is running.");
        JsonNode entry = store.historyEntry(c.getId(), id, ts);
        if (entry instanceof ObjectNode object && "roll".equals(entry.path("type").asText())) return object;
        throw new IllegalArgumentException("That roll is no longer available for a feature reaction.");
    }

    void broadcastRollUpdate(ObjectNode roll) {
        ObjectNode update = messageTree(new ServerMessage.RollUpdate(roll.path("id").asLong(), roll.path("ts").asLong(),
                roll.get("outcome"), roll.withArray("featureUses"), roll.get("rewardClaimed"), roll.get("deathResult"),
                roll.has("deathMove") ? roll.get("featureRoll") : null, roll.path("total"), roll.path("expression"),
                roll.path("rolls"), roll.get("breakdown"), roll.get("helpAlly"), roll.get("preset"), roll.get("usedOptions")));
        String toId = roll.path("toId").asText("");
        String fromId = roll.path("fromId").asText("");
        if (toId.isEmpty()) {
            channels().broadcast(update.toString());
        } else {
            String json = update.toString();
            for (OnlineClient client : channels().clients.values())
                if (client.playerId.equals(toId) || client.playerId.equals(fromId)) channels().sendTo(client.ctx, json);
        }
        if (toId.isEmpty() || "dm".equals(toId) || "dm".equals(fromId)) chat().toDm(update);
        tagTeams().rollUpdated(roll);
        groupActions().rollUpdated(roll);
        reactionRolls().rollUpdated(roll);
    }

    static boolean containsText(ArrayNode list, String value) {
        for (JsonNode entry : list) if (value.equals(entry.asText())) return true;
        return false;
    }

    static String rollKey(long id, long ts) {
        return id + ":" + ts;
    }

    void onRoll(OnlineClient client, JsonNode received) {
        synchronized (lock) {
            JsonNode message = received;
            DicePresets.Resolved preset = null;
            if (received.has("preset")) {
                // A dice preset: rolled as its own plain message (its dice expression, recipient and whisper flag only).
                try {
                    preset = dicePresets().resolveRoll(received);
                } catch (IllegalArgumentException e) {
                    channels().sendTo(client.ctx, channels().error(e.getMessage()));
                    return;
                }
                message = presetMessage(received, preset);
            } else if (received.has(PRESET_ROLL)) {
                message = ((ObjectNode) received.deepCopy()).without(PRESET_ROLL);
            }
            roll(client, message, preset);
        }
    }

    private void roll(OnlineClient client, JsonNode msg, DicePresets.Resolved preset) {
        synchronized (lock) {
            String invisibilityRef = invisibilityRollRef(client, msg);
            if (invisibilityRef != null && invisibilityRolls.containsKey(invisibilityRef)) {
                channels().sendTo(client.ctx, invisibilityRolls.get(invisibilityRef).toString());
                return;
            }
            ObjectNode rollSource;
            RollResolver.ResolvedDice resolved;
            String to;
            ObjectNode helpPool = null;
            try {
                to = chat().chatRecipient(msg);
                // A roll with v2 help names its helper dice, which the host pools with the roll's own advantage die.
                if (msg.has("advantagePool")) helpPool = HelpAllyRules.pool(msg);
                rollSource = RollResolver.rollSource(msg);
                UsedRollOptions.parse(msg); // checked here; postRoll copies them onto the card
                verifyRollerSources(client, msg);
                if (msg.has("consequence") && (!msg.path("consequence").isTextual() || msg.path("consequence").asText().isBlank()
                        || msg.path("consequence").asText().length() > 1000))
                    throw new IllegalArgumentException("Invalid roll consequence.");
                resolved = new RollResolver(config.maxDice(), diceRandom).resolve(msg);
            } catch (IllegalArgumentException e) {
                LOG.info("Refused a roll from {}: {}", client.logLabel(), e.getMessage());
                channels().sendTo(client.ctx, channels().error(e.getMessage()));
                return;
            }
            PhysicalDice.Plan playerPlan = diceThrows().playerPlan(client, msg);
            // A dice preset's dice are thrown printing its side texts.
            PhysicalDice.Plan plan = playerPlan == null ? null : playerPlan.withFaces(preset == null ? null : preset.dieFaces());
            if (plan == null) {
                // Dice that depend on earlier faces (Combo Dice, rerolls, exploding dice, bonus dice for ones): thrown in stages.
                List<Integer> first = PhysicalDice.conditional(msg) && diceThrows().throwsFor(client) ? firstStage(msg) : null;
                if (first != null) throwStage(new StagedRoll(client, msg, to, rollSource, helpPool), List.of(), List.of(), first);
                else postRoll(client, msg, to, rollSource, helpPool, resolved, null, diceRandom);
                return;
            }
            // Thrown on the tray: resolved with the roller's faces once their dice stopped (see DiceThrowService). An attack
            // with a Reloading weapon throws its reloading die with the attack's dice, after them.
            String throwId = DiceThrowService.newThrowId();
            ObjectNode source = rollSource, pool = helpPool;
            List<Integer> reload = plan.roles().contains("hope") ? reloadingSides(client, msg) : List.of();
            if (!reload.isEmpty() && !DiceThrowService.trayDice(concat(plan.sides(), reload))) reload = List.of();
            List<Integer> reloadSides = reload;
            PhysicalDice.Plan thrown = reloadSides.isEmpty() ? plan : new PhysicalDice.Plan(concat(plan.sides(), reloadSides),
                    concat(plan.roles(), Collections.nCopies(reloadSides.size(), "other")));
            int rolled = plan.sides().size();
            diceThrows().startPlayerThrow(throwId, thrown, client, ChatService.recipientId(to), helperDice(msg, helpPool),
                    faces -> postRoll(client, msg, to, source, pool, thrownDice(msg, plan, faces == null ? null : faces.subList(0, rolled)),
                            throwId, faces == null || reloadSides.isEmpty() ? diceRandom
                                    : new PhysicalDice.Thrown(reloadSides, faces.subList(rolled, faces.size()), diceRandom)));
        }
    }

    /** The helpers of a roll's Help an Ally dice by die index (empty without help dice or a stored roller sheet). */
    private Map<Integer, String> helperDice(JsonNode msg, ObjectNode helpPool) {
        Campaign.Actor actor = helpPool == null || campaign() == null ? null : campaign().actor(msg.path("actorId").asText(""));
        if (actor == null) return Map.of();
        try {
            return HelpAllyRules.helperDice(msg, sheets().storedSheet(actor.getId()), config.maxDice());
        } catch (IOException | RuntimeException e) {
            return Map.of(); // cosmetic only: the help dice keep the roller's design
        }
    }

    /** A player's roll thrown in stages ({@link PhysicalDice#stage}), with what posting it needs. */
    private record StagedRoll(OnlineClient client, JsonNode msg, String to, ObjectNode rollSource, ObjectNode helpPool) {
    }

    /** The first throw of a roll thrown in stages, or null when it is rolled at once (no tray dice, more than fit). */
    private List<Integer> firstStage(JsonNode msg) {
        try {
            PhysicalDice.Stage stage = PhysicalDice.stage(msg, config.maxDice(), List.of(), List.of());
            return stage.resolved() == null && DiceThrowService.trayDice(stage.next()) ? stage.next() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Throws the next dice of a roll thrown in stages ({@code next}, after the thrown {@code sides} with their {@code faces}).
     * Once they stopped (under the lock), the roll resolves with every face so far: it is posted, or its next dice are
     * thrown by the same roller. When no faces arrived in time, the table was turned off or the roller's pages no longer
     * simulate, or the next dice do not fit the tray, the host rolls the rest at once. The card names the last throw.
     */
    private void throwStage(StagedRoll roll, List<Integer> sides, List<Integer> faces, List<Integer> next) {
        String throwId = DiceThrowService.newThrowId();
        PhysicalDice.Plan plan = new PhysicalDice.Plan(next, Collections.nCopies(next.size(), "other"));
        diceThrows().startPlayerThrow(throwId, plan, roll.client(), ChatService.recipientId(roll.to()), thrown -> {
            if (thrown == null) {
                postStaged(roll, hostRest(roll.msg(), sides, faces), throwId);
                return;
            }
            List<Integer> allSides = concat(sides, next), allFaces = concat(faces, thrown);
            PhysicalDice.Stage stage;
            try {
                stage = PhysicalDice.stage(roll.msg(), config.maxDice(), allSides, allFaces);
            } catch (IllegalStateException e) {
                LOG.warn("A thrown roll did not take its faces ({}); the host rolls it", e.getMessage());
                postStaged(roll, new RollResolver(config.maxDice(), diceRandom).resolve(roll.msg()), throwId);
                return;
            }
            if (stage.resolved() != null) postStaged(roll, stage.resolved(), throwId);
            else if (diceThrows().throwsFor(roll.client()) && DiceThrowService.trayDice(stage.next()))
                throwStage(roll, allSides, allFaces, stage.next());
            else postStaged(roll, hostRest(roll.msg(), allSides, allFaces), throwId);
        });
    }

    /** A roll thrown in stages resolved with the faces thrown so far and the host's dice for the rest. */
    private RollResolver.ResolvedDice hostRest(JsonNode msg, List<Integer> sides, List<Integer> faces) {
        return new RollResolver(config.maxDice(), new PhysicalDice.Thrown(sides, faces, diceRandom)).resolve(msg);
    }

    private void postStaged(StagedRoll roll, RollResolver.ResolvedDice resolved, String throwId) {
        postRoll(roll.client(), roll.msg(), roll.to(), roll.rollSource(), roll.helpPool(), resolved, throwId, diceRandom);
    }

    private static <T> List<T> concat(List<T> first, List<T> second) {
        List<T> all = new java.util.ArrayList<>(first);
        all.addAll(second);
        return List.copyOf(all);
    }

    /**
     * The dice of the Reloading check a player's attack roll would make on the roller's stored sheet (empty when it makes
     * none), thrown with the attack's dice. The check itself is made again, with the sheet as it is, when the roll is posted.
     */
    private List<Integer> reloadingSides(OnlineClient client, JsonNode msg) {
        Campaign.Actor actor = campaign() == null ? null : campaign().actor(msg.path("actorId").asText(""));
        if (actor == null || !client.playerId.equals(actor.getOwnerId())) return List.of();
        try {
            ObjectNode probe = MAPPER.createObjectNode();
            copyHints(msg, probe);
            HostWeaponRules.Reloading reloading = reloadingCheck(sheets().storedSheet(actor.getId()), probe);
            if (reloading == null) return List.of();
            return PhysicalDice.sides(random -> DiceRoller.roll(reloading.dice(), config.maxDice(), random));
        } catch (IOException | RuntimeException e) {
            return List.of(); // the check at posting refuses or rolls it
        }
    }

    /** A thrown DM roll rolled with the faces its dice showed, or with the host's dice when none arrived or they do not fit. */
    private DiceRoller.Result thrownDmDice(String expression, PhysicalDice.Plan plan, List<Integer> faces) {
        if (faces != null) {
            try {
                return DiceRoller.roll(expression, config.maxDice(), new PhysicalDice.FixedFaces(plan.sides(), faces));
            } catch (IllegalStateException e) {
                LOG.warn("A thrown DM roll did not take its faces ({}); the host rolls it", e.getMessage());
            }
        }
        return DiceRoller.roll(expression, config.maxDice(), diceRandom);
    }

    /** A thrown roll resolved with the faces its dice showed, or with the host's dice when none arrived in time. */
    private RollResolver.ResolvedDice thrownDice(JsonNode msg, PhysicalDice.Plan plan, List<Integer> faces) {
        if (faces != null) {
            try {
                return new RollResolver(config.maxDice(), new PhysicalDice.FixedFaces(plan.sides(), faces)).resolve(msg);
            } catch (IllegalStateException e) {
                LOG.warn("A thrown roll did not take its faces ({}); the host rolls it", e.getMessage());
            }
        }
        return new RollResolver(config.maxDice(), diceRandom).resolve(msg);
    }

    /** The field of a preset roll's message that carries its resolution (set by the host, never read from a player). */
    static final String PRESET_ROLL = "presetRoll";

    /**
     * The message a player's preset roll is rolled as: its dice expression, recipient and whisper flag, and the resolved
     * preset ({@link #PRESET_ROLL}: the preset as it is now and the arguments) for posting its card with the faces.
     */
    static ObjectNode presetMessage(JsonNode received, DicePresets.Resolved preset) {
        ObjectNode msg = MAPPER.createObjectNode().put("type", "roll").put("expression", preset.expression());
        for (String field : List.of("toId", "whisper")) if (received.has(field)) msg.set(field, received.get(field));
        ObjectNode resolved = msg.putObject(PRESET_ROLL);
        resolved.set("preset", preset.preset().toJson());
        preset.args().forEach(resolved.putArray("args")::add);
        return msg;
    }

    /** The resolution a preset roll's message carries ({@link #presetMessage}), or null when it no longer reads. */
    static DicePresets.Resolved presetOf(JsonNode msg) {
        try {
            JsonNode resolved = msg.path(PRESET_ROLL);
            return DicePresets.resolve(DicePresets.parse(resolved.get("preset"), null), DicePresets.typedArguments(resolved.get("args")));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Posts a resolved player roll; {@code throwId} names the physical throw it came from (null: rolled instantly). */
    private void postRoll(OnlineClient client, JsonNode msg, String to, ObjectNode rollSource, ObjectNode helpPool,
                          RollResolver.ResolvedDice resolved, String throwId, Random reloadDice) {
        synchronized (lock) {
            DiceRoller.Result result = resolved.result();
            long id;
            synchronized (lock) {
                id = ++chat().chatId;
            }
            ObjectNode out = messageTree(new ServerMessage.Roll(id, System.currentTimeMillis(), client.playerId,
                    chat().chatName(client.playerId, client.playerName), chat().chatArtwork(client.playerId),
                    ChatService.recipientId(to), chat().recipientName(to), null, result.expression(), result.rolls(),
                    result.total(), null));
            if (throwId != null) out.put("throwId", throwId);
            if (msg.has(PRESET_ROLL)) {
                DicePresets.Resolved preset = presetOf(msg);
                if (preset != null) out.set("preset", preset.card(result.rolls()));
            }
            if (rollSource != null) out.set("rollSource", rollSource);
            ArrayNode usedOptions = UsedRollOptions.parse(msg);
            if (usedOptions != null) out.set("usedOptions", usedOptions);
            if (resolved.breakdown() != null) putBreakdown(out, msg, resolved);
            if (helpPool != null) {
                out.set("helpAlly", helpPool);
                HelpAllyRules.refreshPool(out);
            }
            // A v2 chat roll's consequence: a line under the source's name, with
            // {result} replaced by the total only the host knows.
            if (msg.has("consequence"))
                out.putObject("featureRoll").put("name", rollSource != null ? rollSource.path("name").asText("") : msg.path("label").asText(""))
                        .put("result", result.total())
                        .put("consequence", TextTemplates.format(msg.path("consequence").asText(), Map.of("result", result.total())));
            completeRoll(client, msg, out, to, result, reloadDice);
            String rolled = rollSource != null ? rollSource.path("name").asText("") : msg.path("label").asText("");
            String actorId = msg.path("actorId").asText("");
            LOG.info("{} rolled{}{}: {} = {}{}", client.logLabel(),
                    actorId.isEmpty() ? "" : " for " + players().actorName(actorId),
                    rolled.isBlank() ? "" : " '" + Log.clean(rolled) + "'", result.expression(), result.total(),
                    to == null ? "" : " (whisper)");
        }
    }

    /**
     * Checks the sources a player's roll for their own character names: a copied card must still be the character's, and a
     * selected effect option must be a v2 one whose source actor is enabled.
     */
    private void verifyRollerSources(OnlineClient client, JsonNode msg) {
        Campaign.Actor roller = campaign() == null ? null : campaign().actor(msg.path("actorId").asText());
        if (roller == null || !client.playerId.equals(roller.getOwnerId())) return;
        ObjectNode rollerSheet = null;
        for (String tag : msg.path("source").asText("").split(",")) {
            if (tag.startsWith("card:Copycat/")) {
                try {
                    if (rollerSheet == null) rollerSheet = sheets().storedSheet(roller.getId());
                    sheets().featureSource(rollerSheet, tag);
                }
                catch (IOException e) { throw new IllegalArgumentException("Could not verify the copied card.", e); }
            }
            if (tag.startsWith("option:effect:")) {
                try {
                    if (rollerSheet == null) rollerSheet = sheets().storedSheet(roller.getId());
                } catch (IOException e) { throw new IllegalArgumentException("Could not verify the selected effect.", e); }
                for (JsonNode effect : rollerSheet.path("effects")) {
                    String prefix = "option:effect:" + effect.path("id").asText() + ":";
                    Campaign.Actor source = campaign().actor(effect.path("sourceActorId").asText());
                    // A v2 DM effect's options commit after the send ; a leftover version-1 one fails visibly.
                    if (tag.startsWith(prefix) && effect.path("dmManaged").asBoolean() && !DmCustomEffects.isV2(effect))
                        throw new IllegalArgumentException(SourceAutomation.legacyProblem(effect.path("name").asText("")));
                    if (tag.startsWith(prefix) && source != null && source.isDisabled())
                        throw new IllegalArgumentException("The selected effect's source actor is disabled.");
                }
            }
        }
    }

    /** The posted roll's breakdown: its entries with their notes and option tags, and the doubling and Combo Dice markers. */
    private static void putBreakdown(ObjectNode out, JsonNode msg, RollResolver.ResolvedDice resolved) {
        List<ArrayNode> breakdownNotes = resolved.notes();
        ArrayNode details = MAPPER.valueToTree(resolved.breakdown());
        for (int i = 0; i < breakdownNotes.size(); i++) {
            if (!breakdownNotes.get(i).isEmpty()) {
                ((ObjectNode)details.get(i)).set("notes", breakdownNotes.get(i));
            }
        }
        tagOptionDetails(details, msg.path("contributions"));
        if (resolved.doublingEntry() >= 0 && details.get(resolved.doublingEntry()) instanceof ObjectNode doubling)
            doubling.put(PostedRollEdits.DOUBLING_ENTRY, true);
        if (resolved.comboEntry() >= 0 && details.get(resolved.comboEntry()) instanceof ObjectNode combo)
            combo.put(PostedRollEdits.COMBO_ENTRY, true);
        // This roll's entries are marked, so an unmarked entry is never read as Combo Dice by its label.
        out.put(PostedRollEdits.MARKED_ENTRIES, true);
        out.set("breakdown", details);
    }

    /**
     * A roll option's contribution may name its {@code option:} roll tag ({@code option}); the breakdown entry of that
     * contribution (the first untagged entry with its label) keeps it, so after-roll rules can tell which option rolled which die
     * ({@code event.roll.dice[].option}). An invalid tag is ignored, as the field is informational.
     */
    static void tagOptionDetails(ArrayNode details, JsonNode contributions) {
        if (!contributions.isArray()) return;
        for (JsonNode part : contributions) {
            String tag = part.path("option").asText("");
            if (!tag.startsWith("option:") || tag.length() > 600 || tag.contains(",")) continue;
            for (JsonNode detail : details)
                if (detail instanceof ObjectNode node && !node.has("option")
                        && node.path("label").asText().equals(part.path("label").asText("").strip())) {
                    node.put("option", tag);
                    // The sides of dice a feature maximized in this tagged entry (each a constant of its expression),
                    // which a repostRoll may remove as dice (RepostedRolls). Kept only when every value is a valid die.
                    JsonNode maximized = part.path("maximized");
                    if (maximized.isArray() && !maximized.isEmpty() && maximized.size() <= 100
                            && StreamSupport.stream(maximized.spliterator(), false)
                                .allMatch(sides -> sides.isInt() && sides.asInt() >= 2 && sides.asInt() <= 1000))
                        node.set("maximized", maximized.deepCopy());
                    break;
                }
        }
    }

    /** Opaque hints that let the roller's own client attach buttons (Damage, rerolls) to the chat card. */
    private static void copyHints(JsonNode msg, ObjectNode out) {
        for (String hint : new String[]{"ref", "actorId", "source", "weapon"}) {
            String value = msg.path(hint).asText("").strip();
            if (!value.isEmpty()) {
                int maxLength = "source".equals(hint) ? 4096 : 80;
                out.put(hint, value.length() > maxLength ? value.substring(0, maxLength) : value);
            }
        }
    }

    private void completeRoll(OnlineClient client, JsonNode msg, ObjectNode out, String to, DiceRoller.Result result,
                              Random reloadDice) {
        String invisibilityRef = invisibilityRollRef(client, msg);
        String label = msg.path("label").asText("").strip();
        if (!label.isEmpty()) {
            out.put("label", label.length() > 80 ? label.substring(0, 80) : label);
        }
        copyHints(msg, out);
        if ("duality".equals(msg.path("kind").asText("")) && result.expression().matches(DUALITY_EXPRESSION)) {
            out.put("kind", "duality");
            if (!List.of(out.path("source").asText("").split(",")).contains("reaction"))
                out.put("rewardClaimed", false);
            if (msg.path("difficulty").isInt()) {
                out.put("difficulty", msg.path("difficulty").asInt());
            }
        }
        try {
            // The roller's sheet-derived roll identity, which other characters' after-roll triggers read (automation v2).
            Campaign.Actor roller = campaign() == null ? null : campaign().actor(out.path("actorId").asText(""));
            String stored = roller == null || !client.playerId.equals(roller.getOwnerId()) ? null
                    : store.loadSheet(campaign().getId(), roller.getId());
            if (stored != null) out.set("rollIdentity", RollIdentity.derive(sheets().hydrateSheet(roller.getId(), stored), out, CharacterSheetRules.disabledActors(campaign()), campaign().getFear()));
        } catch (IOException | IllegalArgumentException e) {
            // An unreadable catalog file fails hydration with IllegalArgumentException; the roll is not posted.
            channels().sendTo(client.ctx, channels().error("Could not read the character sheet for this roll: " + e.getMessage()));
            return;
        }
        sessionRolls.add(rollKey(out.path("id").asLong(), out.path("ts").asLong()));
        // A roll working on a potion advances its countdown; the roll card shows how far (`projectProgress`), and the report of a
        // potion it finishes follows the roll.
        List<ObjectNode> potionReports = new ArrayList<>();
        potions().afterRoll(client.playerId, out, potionReports);
        try {
            boolean persisted = applyAutomaticFeatureTriggers(client, out, reloadDice);
            if (persisted && invisibilityRef != null) invisibilityRolls.put(invisibilityRef, out.deepCopy());
            chat().deliver(out, to, !persisted);
            for (ObjectNode report : potionReports) chat().deliver(report, null, false);
            tagTeams().afterRoll(client.playerId, out);
            groupActions().afterRoll(client.playerId, out);
            reactionRolls().afterRoll(client.playerId, out);
        } catch (IOException | IllegalArgumentException e) {
            sessionRolls.remove(rollKey(out.path("id").asLong(), out.path("ts").asLong()));
            channels().sendTo(client.ctx, channels().error("Could not apply the automatic feature: " + e.getMessage()));
        }
    }

    /**
     * The host's part of a posted roll (v2 only): the v2 effect lifecycle's events of the roll, a reloading
     * weapon's check, and the spend of a v2 Invisibility token is left to the roll's batch. Version-1 parts (DM effect uses, chat
     * benefits and host-paid action rolls of card actions, automatic rest uses, automatic feature triggers, {@code expendOn},
     * Spellcast success steps and effect ends) are not run; a roll that names a leftover version-1 source fails visibly
     * ({@link #requireCurrentTags}).
     */
    private boolean applyAutomaticFeatureTriggers(OnlineClient client, ObjectNode roll, Random reloadDice) throws IOException {
        synchronized (lock) {
            Campaign.Actor actor = campaign().actor(roll.path("actorId").asText());
            if (actor == null || !client.playerId.equals(actor.getOwnerId())) return false;
            ObjectNode sheet = sheets().storedSheet(actor.getId());
            List<String> tags = List.of(roll.path("source").asText("").split(","));
            requireCurrentTags(sheet, tags);
            boolean changed = false;
            if ("duality".equals(roll.path("kind").asText())) changed = applyReloading(sheet, roll, reloadDice);
            // The v2 effect lifecycle's attack.made, action.used and damage.dealt events of this roll (on a damage or plain
            // roll, damage.dealt ends an effect once the damage roll was sent). The roll is not in chat yet; nothing waits on a host
            // round trip.
            HostEffectLifecycle.Outcome lifecycle = HostEffectLifecycle.afterRoll(sheet, actor.getId(), roll, campaign());
            changed |= lifecycle.changed();
            if (!lifecycle.lines().isEmpty()) {
                roll.putObject("featureRoll").put("name", "Card automation").put("result", roll.path("total").asInt())
                        .put("consequence", String.join(" ", lifecycle.lines()));
                changed = true;
            }
            if (!changed) return false;
            Map<String, ObjectNode> changedSheets = new LinkedHashMap<>();
            changedSheets.put(actor.getId(), sheet);
            commits().commitFeatureSheets(changedSheets, roll, true);
            commits().sendFeatureState(actor, sheet);
            return true;
        }
    }

    /**
     * Refuses a roll whose tags name a source of the roller that has leftover version-1 automation (a feature, card or spell key, a
     * card action's {@code featureAction:} tag, or a version-1 effect's {@code option:effect:} tag), with that source's problem. The host
     * never runs version-1 roll automation, so the roll is not posted as if it had none.
     */
    private void requireCurrentTags(ObjectNode sheet, List<String> tags) {
        for (String tag : tags) {
            String key = tag.startsWith("featureAction:") && tag.lastIndexOf(':') > "featureAction:".length()
                    ? tag.substring("featureAction:".length(), tag.lastIndexOf(':')) : tag;
            if (key.startsWith("option:effect:")) {
                String id = key.substring("option:effect:".length()).split(":", 2)[0];
                for (JsonNode effect : sheet.path("effects"))
                    if (id.equals(effect.path("id").asText()) && !effect.has("key") && !SourceAutomation.of(effect.path("automation")).isV2())
                        throw new IllegalArgumentException(SourceAutomation.legacyProblem(effect.path("name").asText("")));
                continue;
            }
            if (!key.startsWith("feat:") && !key.startsWith("card:")) continue;
            JsonNode source;
            try {
                source = sheets().featureSource(sheet, key);
            } catch (IllegalArgumentException missing) {
                continue; // a card or feature the roller does not hold (a catalog spell named by its book)
            }
            String name = source.path("name").asText("");
            sheets().sourceAutomation(key, name, source.path("automation")).requireCurrent(name);
        }
    }

    /**
     * The expend check: a die of the option's own breakdown entry (by its contribution label) shows the face. The v2 conversion
     * is compared with this check on shared cases (expend-parity.json).
     */
    static boolean optionDieShows(JsonNode roll, String label, int face) {
        for (JsonNode detail : roll.path("breakdown"))
            if (label.equals(detail.path("label").asText()))
                for (JsonNode value : detail.path("rolls")) if (value.asInt() == face) return true;
        return false;
    }

    /** Mirrors the browser's roll-option contribution label: source and option names without adjacent duplicates. */
    static String optionContributionLabel(String source, String option) {
        String label;
        if (option.isBlank() || option.equals(source)) label = source;
        else if (option.startsWith(source + " (") || option.startsWith(source + ":") || option.startsWith(source + " - ")) label = option;
        else label = source + " - " + option;
        return label.length() > 120 ? label.substring(0, 120) : label;
    }

    /**
     * HP/Stress capacity from the v2 slot grants of
     * the sheet's sources ({@code grant} of {@code hp}/{@code stress}, as the browser folds them), read through the stat fold.
     */
    void reconcileCapacity(ObjectNode sheet) {
        PassiveStatFold fold = weaponFold(sheet);
        DmCustomEffects.reconcileCapacity(sheet, kind -> (int) fold.total(List.of(kind)));
    }

    /** The sheet's passive fold (v2 passive operations of its runnable sources), for host reads of converted weapon fields. */
    private PassiveStatFold weaponFold(JsonNode sheet) {
        return CharacterSheetRules.lifecycleFold(sheet, campaign().getFear(), CharacterSheetRules.disabledActors(campaign()));
    }

    /**
     * The Unloaded effect a failed Reloading check puts on the sheet: a v2 effect instance whose action rule "Reload"
     * marks a Stress and ends it. {@code unloadedWeapon} is host-written instance data (never authored) that both attack
     * blockers read by weapon name, as they read {@code manualChanges} or {@code sourceKey}.
     */
    static ObjectNode unloadedEffect(String weaponName) {
        // The effect's name, text and Reload label are shared texts (every reloading weapon words them alike).
        Map<String, String> weapon = Map.of("weapon", weaponName);
        String effectName = TextCatalog.sharedText("effect.unloaded.name", weapon);
        ObjectNode effect = JsonNodeFactory.instance.objectNode();
        effect.put("id", "reload-" + UUID.randomUUID()).put("key", effectName).put("name", effectName)
                .put("kind", "debuff").put("stacking", "replaceKey")
                .put("text", TextCatalog.sharedText("effect.unloaded.text", weapon));
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject();
        rule.put("id", "action-reload").put("label", TextCatalog.sharedText("effect.unloaded.reload"));
        rule.putObject("trigger").put("type", "action");
        ArrayNode steps = rule.putArray("steps");
        ObjectNode spend = steps.addObject().put("type", "spend");
        spend.putObject("resource").put("track", "stress");
        spend.put("amount", 1);
        steps.addObject().put("type", "removeEffect").put("self", true);
        effect.put("until", "manual").put("unloadedWeapon", weaponName).put("source", weaponName);
        // The Reload button and its report title, as they were shown.
        RuleTexts.fillEffect(effect);
        return effect;
    }

    /** The Reloading check an attack roll with the roll's weapon makes on the sheet, or null when it makes none. */
    private HostWeaponRules.Reloading reloadingCheck(ObjectNode sheet, ObjectNode roll) {
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        String weaponName = roll.path("weapon").asText("");
        if (!tags.contains("attack") || tags.contains("reroll") || weaponName.isBlank()) return null;
        JsonNode weapon = null;
        for (JsonNode candidate : sheet.path("activeWeapons"))
            if (weaponName.equals(candidate.path("name").asText())) weapon = candidate;
        if (weapon == null) return null;
        // Reloading through SourceAutomation (the weapon's v2 passive reloading step).
        return HostWeaponRules.reloading(
                sheets().sourceAutomation("weapon:" + weaponName, weaponName, weapon.path("automation")), weapon, weaponFold(sheet));
    }

    /** The Reloading check of an attack roll, with the faces of its thrown reloading die ({@code random}) or the host's dice. */
    private boolean applyReloading(ObjectNode sheet, ObjectNode roll, Random random) {
        HostWeaponRules.Reloading reloading = reloadingCheck(sheet, roll);
        if (reloading == null) return false;
        String weaponName = roll.path("weapon").asText("");
        for (JsonNode effect : sheet.path("effects"))
            if (weaponName.equals(effect.path("unloadedWeapon").asText()))
                throw new IllegalArgumentException(TextCatalog.sharedText("blocked.unloaded", Map.of("weapon", weaponName)));
        DiceRoller.Result check = DiceRoller.roll(reloading.dice(), config.maxDice(), random);
        int fail = reloading.fail();
        String die = reloading.dice().replaceFirst("^1d", "d");
        // The check's lines are shared texts.
        Map<String, Object> vars = Map.of("dice", die, "result", check.total(), "weapon", weaponName);
        String consequence;
        if (check.total() == fail) {
            sheet.withArray("effects").add(unloadedEffect(weaponName));
            sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
            consequence = TextCatalog.sharedText("roll.reloading.unloaded", vars);
        } else consequence = TextCatalog.sharedText("roll.reloading.loaded", vars);
        JsonNode existing = roll.path("featureRoll");
        if (existing.isObject())
            ((ObjectNode) existing).put("consequence", existing.path("consequence").asText() + " " + consequence);
        else roll.putObject("featureRoll").put("name", TextCatalog.sharedText("roll.reloading.name")).put("result", check.total()).put("consequence", consequence);
        return true;
    }

    private String invisibilityRollRef(OnlineClient client, JsonNode request) {
        if (!request.path("source").asText().contains("option:effect:")) return null;
        String ref = request.path("ref").asText();
        if (ref.isBlank() || ref.length() > 80) return null;
        return channels().sessionId + ":" + client.playerId + ":" + request.path("actorId").asText() + ":" + ref;
    }
}
