package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.RuleTexts;
import dmmt.online.automation.SourceAutomation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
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

    private static final Pattern DICE_TERM =
            Pattern.compile("([+-]?)(\\d*d\\d+(?:kh\\d+)?)");

    DiceService(SessionContext session) {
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
        DiceRoller.Result result;
        try {
            result = DiceRoller.roll(expression, config.maxDice(), diceRandom);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        String to = toPlayerId == null || toPlayerId.isEmpty() ? null : toPlayerId;
        if (to != null && session.channels.clients.values().stream().noneMatch(client -> to.equals(client.playerId))) {
            return "Whisper recipient is offline. Choose another recipient.";
        }
        ObjectNode out = MAPPER.createObjectNode();
        synchronized (lock) {
            out.put("id", ++session.chat.chatId);
        }
        out.put("type", "roll").put("ts", System.currentTimeMillis());
        out.put("fromId", "dm").put("from", "DM");
        session.chat.putRecipient(out, to);
        ArrayNode rolls = MAPPER.createArrayNode();
        result.rolls().forEach(rolls::add);
        if (secret) {
            out.put("secret", true);
            out.put("expression", maskExpression(result.expression()));
            ArrayNode hidden = out.putArray("rolls");
            result.rolls().forEach(v -> hidden.add(0));
            out.put("total", 0);
            ObjectNode real = out.putObject("secretReal");
            real.put("expression", result.expression());
            real.set("rolls", rolls);
            real.put("total", result.total());
        } else {
            out.put("expression", result.expression());
            out.set("rolls", rolls);
            out.put("total", result.total());
        }
        session.chat.deliver(out, to);
        return null;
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
        ObjectNode update = MAPPER.createObjectNode().put("type", "rollUpdate").put("id", roll.path("id").asLong())
                .put("ts", roll.path("ts").asLong());
        if (roll.has("outcome")) update.set("outcome", roll.get("outcome"));
        update.set("featureUses", roll.withArray("featureUses"));
        if (roll.has("rewardClaimed")) update.set("rewardClaimed", roll.get("rewardClaimed"));
        if (roll.has("deathResult")) update.set("deathResult", roll.get("deathResult"));
        if (roll.has("deathMove") && roll.has("featureRoll")) update.set("featureRoll", roll.get("featureRoll"));
        update.set("total", roll.path("total"));
        update.set("expression", roll.path("expression"));
        update.set("rolls", roll.path("rolls"));
        if (roll.has("breakdown")) update.set("breakdown", roll.get("breakdown"));
        if (roll.has("helpAlly")) update.set("helpAlly", roll.get("helpAlly"));
        String toId = roll.path("toId").asText("");
        String fromId = roll.path("fromId").asText("");
        if (toId.isEmpty()) {
            session.channels.broadcast(update.toString());
        } else {
            String json = update.toString();
            for (OnlineClient client : session.channels.clients.values())
                if (client.playerId.equals(toId) || client.playerId.equals(fromId)) session.channels.sendTo(client.ctx, json);
        }
        if (toId.isEmpty() || "dm".equals(toId) || "dm".equals(fromId)) session.chat.toDm(update);
    }

    static boolean containsText(ArrayNode list, String value) {
        for (JsonNode entry : list) if (value.equals(entry.asText())) return true;
        return false;
    }

    static String rollKey(long id, long ts) {
        return id + ":" + ts;
    }

    void onRoll(OnlineClient client, JsonNode msg) {
        synchronized (lock) {
            String invisibilityRef = invisibilityRollRef(client, msg);
            if (invisibilityRef != null && invisibilityRolls.containsKey(invisibilityRef)) {
                session.channels.sendTo(client.ctx, invisibilityRolls.get(invisibilityRef).toString());
                return;
            }
            DiceRoller.Result result;
            ObjectNode rollSource;
            List<DiceRoller.Detail> breakdown = null;
            List<ArrayNode> breakdownNotes = new ArrayList<>();
            int doublingEntry = -1;
            int comboEntry = -1;
            String to;
            ObjectNode helpPool = null;
            try {
                to = session.chat.chatRecipient(msg);
                // A roll with v2 help names its helper dice, which the host pools with the roll's own advantage die.
                if (msg.has("advantagePool")) helpPool = HelpAllyRules.pool(msg);
                rollSource = rollSource(msg);
                Campaign.Actor roller = campaign() == null ? null : campaign().actor(msg.path("actorId").asText());
                if (roller != null && client.playerId.equals(roller.getOwnerId())) {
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
                if (msg.has("consequence") && (!msg.path("consequence").isTextual() || msg.path("consequence").asText().isBlank()
                        || msg.path("consequence").asText().length() > 1000))
                    throw new IllegalArgumentException("Invalid roll consequence.");
                ResolvedDice resolved = resolveDice(msg);
                result = resolved.result();
                breakdown = resolved.breakdown();
                breakdownNotes = resolved.notes();
                doublingEntry = resolved.doublingEntry();
                comboEntry = resolved.comboEntry();
            } catch (IllegalArgumentException e) {
                session.channels.sendTo(client.ctx, session.channels.error(e.getMessage()));
                return;
            }
            ObjectNode out = MAPPER.createObjectNode();
            synchronized (lock) {
                out.put("id", ++session.chat.chatId);
            }
            out.put("type", "roll").put("ts", System.currentTimeMillis());
            out.put("fromId", client.playerId).put("from", session.chat.chatName(client.playerId, client.playerName));
            session.chat.putChatArtwork(out, client.playerId);
            session.chat.putRecipient(out, to);
            out.put("expression", result.expression());
            ArrayNode rolls = out.putArray("rolls");
            result.rolls().forEach(rolls::add);
            out.put("total", result.total());
            if (rollSource != null) out.set("rollSource", rollSource);
            if (breakdown != null) {
                ArrayNode details = MAPPER.valueToTree(breakdown);
                for (int i = 0; i < breakdownNotes.size(); i++) {
                    if (!breakdownNotes.get(i).isEmpty()) {
                        ((ObjectNode)details.get(i)).set("notes", breakdownNotes.get(i));
                    }
                }
                tagOptionDetails(details, msg.path("contributions"));
                if (doublingEntry >= 0 && details.get(doublingEntry) instanceof ObjectNode doubling)
                    doubling.put(PostedRollEdits.DOUBLING_ENTRY, true);
                if (comboEntry >= 0 && details.get(comboEntry) instanceof ObjectNode combo)
                    combo.put(PostedRollEdits.COMBO_ENTRY, true);
                // This roll's entries are marked, so an unmarked entry is never read as Combo Dice by its label.
                out.put(PostedRollEdits.MARKED_ENTRIES, true);
                out.set("breakdown", details);
            }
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
            completeRoll(client, msg, out, to, result);
        }
    }

    /**
     * {@code doublingEntry}: the index of the breakdown entry a doubling feature's doubled part became (-1: none). The
     * posted roll marks it {@code doubling: true}, which later dice edits read instead of the entry's label. {@code comboEntry}: the
     * index of the Combo Dice entry (-1: none); the posted roll marks it {@code comboDice: true}, which dice edits and
     * removals read instead of its label.
     */
    private record ResolvedDice(DiceRoller.Result result, List<DiceRoller.Detail> breakdown, List<ArrayNode> notes, int doublingEntry,
                                int comboEntry) {
        ResolvedDice(DiceRoller.Result result, List<DiceRoller.Detail> breakdown, List<ArrayNode> notes, int comboEntry) {
            this(result, breakdown, notes, -1, comboEntry);
        }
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

    /**
     * The doubling marker of a client roll contribution ({@code doublingOption: {label, options}}): the browser sets it on every
     * contribution of a damage roll an option with the explicit doubling flag ({@code outgoingDamage multiplier: 2}) doubled, with
     * the doubling entry's label (the rule's {@code texts.doubled}) and the applied labels of the doubling options. Null when the
     * contribution has none; an invalid one is refused. (Before TX3b the host recognized three doubling features by their labels.)
     */
    private static JsonNode doublingMarker(JsonNode part) {
        JsonNode marker = part.path("doublingOption");
        if (marker.isMissingNode() || marker.isNull()) return null;
        String label = marker.path("label").asText("").strip();
        if (!marker.isObject() || !marker.path("label").isTextual() || label.isEmpty() || label.length() > 120
                || !marker.path("options").isArray() || marker.path("options").size() > 64
                || !StreamSupport.stream(marker.path("options").spliterator(), false).allMatch(JsonNode::isTextual))
            throw new IllegalArgumentException("Invalid roll contribution");
        return marker;
    }

    /**
     * The breakdown index of the contribution a damage rule's extra dice go to: the first contribution carrying the
     * marker {@code field} (a combo option's {@code combo} label, a matching-dice option's {@code matchingDice: true}), whatever its
     * value (the option may add a modifier too). Before TX3b the host found it by its label (Combo Strike, Sacred Resonance).
     */
    private static int anchorIndex(JsonNode msg, List<DiceRoller.Detail> breakdown, String field) {
        JsonNode parts = msg.path("contributions");
        for (int i = 0; i < parts.size() && i < breakdown.size(); i++) {
            JsonNode marker = parts.get(i).path(field);
            if (marker.isMissingNode() || marker.isNull() || marker.isBoolean() && !marker.asBoolean()) continue;
            return i;
        }
        throw new IllegalArgumentException("combo".equals(field) ? "Invalid Combo Die." : "Invalid roll contribution");
    }

    private ResolvedDice resolveDice(JsonNode msg) {
        JsonNode marker = null;
        if (msg.path("expression").asText().matches("^\\(.*\\)\\*2$") && msg.path("contributions").isArray())
            for (JsonNode part : msg.path("contributions")) {
                JsonNode found = doublingMarker(part);
                if (found != null && marker == null) marker = found;
            }
        if (marker != null) {
            String label = marker.path("label").asText().strip();
            Set<String> options = new HashSet<>();
            for (JsonNode part : msg.path("contributions"))
                if (part.path("doublingOption").path("options") instanceof ArrayNode list) list.forEach(option -> options.add(option.asText()));
            Predicate<JsonNode> isDoublingLabel = node -> options.contains(node.path("label").asText());
            JsonNode doublingSource = null;
            for (JsonNode part : msg.path("contributions"))
                if (isDoublingLabel.test(part) && part.hasNonNull("rollSource"))
                    doublingSource = rollSource(part);
            ObjectNode base = msg.deepCopy();
            base.put("expression", msg.path("expression").asText().replaceFirst("^\\((.*)\\)\\*2$", "$1"));
            ArrayNode contributions = (ArrayNode) base.path("contributions");
            for (int i = contributions.size() - 1; i >= 0; i--) {
                JsonNode part = contributions.get(i);
                String expression = part.path("expression").asText();
                if (!expression.matches("^\\(.*\\)\\*2$"))
                    throw new IllegalArgumentException(label + " must double every damage contribution.");
                String single = expression.replaceFirst("^\\((.*)\\)\\*2$", "$1");
                if ("0".equals(single) && isDoublingLabel.test(part)) {
                    contributions.remove(i);
                    continue;
                }
                ((ObjectNode) part).put("expression", single);
                ((ObjectNode) part).remove("doublingOption");
                if (part.path("notes") instanceof ArrayNode notes)
                    for (int j = notes.size() - 1; j >= 0; j--)
                        if (isDoublingLabel.test(notes.get(j))) notes.remove(j);
            }
            ResolvedDice resolved = resolveDice(base);
            List<DiceRoller.Detail> details = resolved.breakdown() == null
                    ? new ArrayList<>(List.of(new DiceRoller.Detail("Damage", resolved.result().expression(),
                    resolved.result().rolls(), resolved.result().total()))) : new ArrayList<>(resolved.breakdown());
            details.add(new DiceRoller.Detail(label, String.valueOf(resolved.result().total()), List.of(), resolved.result().total(), doublingSource));
            List<ArrayNode> notes = new ArrayList<>(resolved.notes());
            while (notes.size() < details.size()) notes.add(MAPPER.createArrayNode());
            notes.getLast().addObject().put("label", label).put("impact", TextCatalog.sharedText("damage.note.doubledTotal"));
            return new ResolvedDice(new DiceRoller.Result("(" + resolved.result().expression() + ")*2", resolved.result().rolls(),
                    Math.multiplyExact(resolved.result().total(), 2)), details, notes, details.size() - 1, resolved.comboEntry());
        }
        DiceRoller.Result result = DiceRoller.roll(msg.path("expression").asText(""), config.maxDice(), diceRandom);
        List<DiceRoller.Detail> breakdown = null;
        DiceRoller.Detail comboMarker = null;
        List<ArrayNode> breakdownNotes = new ArrayList<>();
            if (msg.has("damageRules")) {
                if (!msg.path("damageRules").isObject() || !List.of(msg.path("source").asText("").split(",")).contains("damage")
                        || "duality".equals(msg.path("kind").asText()))
                    throw new IllegalArgumentException("Brawler dice rules apply only to damage rolls.");
                if (msg.path("damageRules").path("maximumOnes").asBoolean()) result = DiceRoller.maximumOnes(result, config.maxDice());
                if (msg.path("damageRules").has("rerollBelow")) {
                    JsonNode threshold = msg.path("damageRules").path("rerollBelow");
                    if (!threshold.isInt()) throw new IllegalArgumentException("Invalid reroll threshold.");
                    result = DiceRoller.rerollBelow(result, threshold.asInt(), config.maxDice(), diceRandom);
                }
                JsonNode weaponRules = msg.path("damageRules").path("weaponRules");
                if (!weaponRules.isMissingNode() && (!weaponRules.isObject()
                        || weaponRules.has("onesAs") && !weaponRules.path("onesAs").isInt()
                        || weaponRules.has("onesBonus") && (!weaponRules.path("onesBonus").isInt()
                            || weaponRules.path("onesBonus").asInt() < 2 || weaponRules.path("onesBonus").asInt() > 100)
                        || weaponRules.has("explode") && !List.of("once", "repeat").contains(weaponRules.path("explode").asText())
                        || weaponRules.path("label").asText().length() > 60))
                    throw new IllegalArgumentException("Invalid weapon damage rules.");
                rollSource(weaponRules);
                if (weaponRules.has("onesAs")) result = DiceRoller.onesAs(result, weaponRules.path("onesAs").asInt(), config.maxDice());
            }
            if (msg.has("contributions")) {
                JsonNode sources = msg.path("contributions");
                if (!sources.isArray() || sources.isEmpty() || sources.size() > 64) {
                    throw new IllegalArgumentException("Roll contributions must contain 1 to 64 sources");
                }
                List<DiceRoller.Contribution> contributions = new ArrayList<>();
                for (JsonNode source : sources) {
                    String name = source.path("label").asText("").strip();
                    String expression = source.path("expression").asText("");
                    if (name.isEmpty() || name.length() > 120 || expression.length() > 100) {
                        throw new IllegalArgumentException("Invalid roll contribution");
                    }
                    contributions.add(new DiceRoller.Contribution(name, expression));
                    rollSource(source);
                    ArrayNode notes = MAPPER.createArrayNode();
                    if (source.has("notes")) {
                        if (!source.path("notes").isArray() || source.path("notes").size() > 64) {
                            throw new IllegalArgumentException("Invalid roll source notes");
                        }
                        for (JsonNode note : source.path("notes")) {
                            String noteLabel = note.path("label").asText("").strip();
                            String impact = note.path("impact").asText("").strip();
                            if (noteLabel.isEmpty() || noteLabel.length() > 120 || impact.isEmpty() || impact.length() > 120) {
                                throw new IllegalArgumentException("Invalid roll source note");
                            }
                            notes.addObject().put("label", noteLabel).put("impact", impact);
                        }
                    }
                    breakdownNotes.add(notes);
                }
                breakdown = DiceRoller.breakdown(result, contributions, config.maxDice());
                for (int i = 0; i < breakdown.size(); i++) {
                    DiceRoller.Detail detail = breakdown.get(i);
                    breakdown.set(i, new DiceRoller.Detail(detail.label(), detail.expression(), detail.rolls(),
                            detail.total(), rollSource(sources.get(i))));
                }
                // The notes are labelled by the sources the browser names (the damage rules step's label, the reroll
                // option's name); a request without a label gets no note.
                String maximumOnesLabel = noteLabel(msg.path("damageRules").path("maximumOnesLabel"));
                if (msg.path("damageRules").path("maximumOnes").asBoolean() && !breakdownNotes.isEmpty() && maximumOnesLabel != null)
                    breakdownNotes.getFirst().addObject().put("label", maximumOnesLabel).put("impact", TextCatalog.sharedText("damage.note.maximumOnes"));
                String rerollBelowLabel = noteLabel(msg.path("damageRules").path("rerollBelowLabel"));
                if (msg.path("damageRules").has("rerollBelow") && !breakdownNotes.isEmpty() && rerollBelowLabel != null)
                    breakdownNotes.getFirst().addObject().put("label", rerollBelowLabel).put("impact", TextCatalog.sharedText("damage.note.rerollBelow",
                            Map.of("amount", msg.path("damageRules").path("rerollBelow").asInt())));
                JsonNode onesRule = msg.path("damageRules").path("weaponRules");
                if (onesRule.has("onesAs") && !breakdownNotes.isEmpty())
                    breakdownNotes.getFirst().addObject().put("label", onesRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : onesRule.path("label").asText())
                            .put("impact", TextCatalog.sharedText("damage.note.onesAs", Map.of("amount", onesRule.path("onesAs").asInt())));
            }
            String matchingExpression = result.expression();
            JsonNode onesBonusRule = msg.path("damageRules").path("weaponRules");
            int onesBonusDice = onesBonusRule.has("onesBonus") ? DiceRoller.countOnes(result, config.maxDice()) : 0;
            JsonNode explodeRule = msg.path("damageRules").path("weaponRules");
            if (explodeRule.has("explode")) {
                boolean repeat = "repeat".equals(explodeRule.path("explode").asText());
                List<int[]> extraDice = DiceRoller.explode(result, repeat, config.maxDice(), diceRandom);
                if (!extraDice.isEmpty()) {
                    int extra = extraDice.stream().mapToInt(die -> die[1]).sum();
                    // The weapon rule's label the browser sends; an old request without one gets the generic name, not an entry's.
                    String label = explodeRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : explodeRule.path("label").asText();
                    if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                    StringBuilder expression = new StringBuilder();
                    for (int i = 0; i < extraDice.size(); ) {
                        int sides = extraDice.get(i)[0], run = 0;
                        while (i < extraDice.size() && extraDice.get(i)[0] == sides) { run++; i++; }
                        expression.append(expression.isEmpty() ? "" : "+").append(run).append("d").append(sides);
                    }
                    List<Integer> faces = extraDice.stream().map(die -> die[1]).toList();
                    breakdown.add(new DiceRoller.Detail(TextCatalog.sharedText("roll.breakdown.extraDice", Map.of("label", label)), expression.toString(), faces, extra,
                            explodeRule.hasNonNull("rollSource") ? rollSource(explodeRule) : breakdown.getFirst().rollSource()));
                    while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
                    breakdownNotes.get(breakdown.size() - 1).addObject().put("label", label)
                            .put("impact", TextCatalog.sharedText(repeat ? "damage.note.explodeRepeat" : "damage.note.explodeOnce"));
                    List<Integer> all = new ArrayList<>(result.rolls());
                    all.addAll(faces);
                    result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
                }
            }
            if (onesBonusDice > 0) {
                int sides = onesBonusRule.path("onesBonus").asInt();
                if (result.rolls().size() + onesBonusDice > config.maxDice())
                    throw new IllegalArgumentException(TextCatalog.sharedText("damage.error.extraDiceLimit"));
                List<Integer> faces = new ArrayList<>();
                for (int i = 0; i < onesBonusDice; i++) faces.add(diceRandom.nextInt(sides) + 1);
                int extra = faces.stream().mapToInt(Integer::intValue).sum();
                String label = onesBonusRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : onesBonusRule.path("label").asText();
                if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                breakdown.add(new DiceRoller.Detail(TextCatalog.sharedText("roll.breakdown.extraDice", Map.of("label", label)), onesBonusDice + "d" + sides, faces, extra,
                        onesBonusRule.hasNonNull("rollSource") ? rollSource(onesBonusRule) : breakdown.getFirst().rollSource()));
                while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
                breakdownNotes.get(breakdown.size() - 1).addObject().put("label", label)
                        .put("impact", TextCatalog.sharedText("damage.note.onesBonus", Map.of("sides", sides)));
                List<Integer> all = new ArrayList<>(result.rolls());
                all.addAll(faces);
                result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
            }
            // The matching-dice option's own contribution, found before the Combo Dice move entries.
            DiceRoller.Detail matchingAnchor = msg.path("damageRules").path("matchingDice").asBoolean() && breakdown != null
                    ? breakdown.get(anchorIndex(msg, breakdown, "matchingDice")) : null;
            if (msg.path("damageRules").has("comboDie")) {
                JsonNode die = msg.path("damageRules").path("comboDie");
                if (!die.isInt()) throw new IllegalArgumentException("Invalid Combo Die.");
                List<Integer> combo = DiceRoller.combo(die.asInt(), config.maxDice() - result.rolls().size(), diceRandom);
                int extra = combo.stream().mapToInt(Integer::intValue).sum();
                if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                // The combo option's own contribution (its `combo` label, the rule's texts.combo) is where the Combo Dice go.
                int comboIndex = anchorIndex(msg, breakdown, "combo");
                String comboLabel = msg.path("contributions").path(comboIndex).path("combo").asText("").strip();
                if (comboLabel.isEmpty() || comboLabel.length() > 120) throw new IllegalArgumentException("Invalid Combo Die.");
                DiceRoller.Detail comboDetail = new DiceRoller.Detail(comboLabel,
                        combo.size() + "d" + die.asInt(), combo, extra, breakdown.get(comboIndex).rollSource());
                comboMarker = comboDetail;
                ArrayNode comboNotes = MAPPER.createArrayNode();
                // A plain zero contribution becomes the Combo Dice entry; one with its own value stays beside it.
                DiceRoller.Detail anchor = breakdown.get(comboIndex);
                if (anchor.total() == 0 && anchor.rolls().isEmpty() && "0".equals(anchor.expression().strip())) {
                    breakdown.remove(comboIndex);
                    if (comboIndex < breakdownNotes.size()) comboNotes = breakdownNotes.remove(comboIndex);
                }
                while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
                breakdown.add(comboDetail);
                breakdownNotes.add(comboNotes);
                List<Integer> all = new ArrayList<>(result.rolls());
                all.addAll(combo);
                result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
            }
            if (msg.path("damageRules").path("matchingDice").asBoolean()) {
                List<Integer> bonuses = DiceRoller.matchingDiceBonuses(
                        new DiceRoller.Result(matchingExpression, result.rolls(), result.total()), config.maxDice());
                int extra = bonuses.stream().mapToInt(Integer::intValue).sum();
                if (breakdown == null) breakdown = new ArrayList<>(List.of(
                        new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                // The matching-dice option's own contribution (`matchingDice: true`) shows the bonus, under its label.
                if (matchingAnchor == null) throw new IllegalArgumentException("Invalid roll contribution");
                int resonanceIndex = -1;
                for (int i = 0; i < breakdown.size(); i++) if (breakdown.get(i) == matchingAnchor) resonanceIndex = i;
                if (resonanceIndex < 0) throw new IllegalArgumentException("Invalid roll contribution");
                DiceRoller.Detail detail = breakdown.get(resonanceIndex);
                // A plain zero contribution shows the bonus; one with its own value adds it.
                boolean plain = detail.total() == 0 && detail.rolls().isEmpty() && "0".equals(detail.expression().strip());
                breakdown.set(resonanceIndex, plain ? new DiceRoller.Detail(detail.label(), String.valueOf(extra), List.of(), extra, detail.rollSource())
                        : new DiceRoller.Detail(detail.label(), detail.expression() + "+" + extra, detail.rolls(),
                                Math.addExact(detail.total(), extra), detail.rollSource()));
                while (breakdownNotes.size() <= resonanceIndex) breakdownNotes.add(MAPPER.createArrayNode());
                breakdownNotes.get(resonanceIndex).addObject().put("label", TextCatalog.sharedText("damage.note.matchedLabel"))
                        .put("impact", TextCatalog.sharedText("damage.note.matched", Map.of("amount", extra)));
                result = new DiceRoller.Result(result.expression(), result.rolls(), result.total() + extra);
            }
        if (breakdown != null) {
            while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
            for (int i = breakdown.size() - 1; i > 0; i--) {
                DiceRoller.Detail previous = breakdown.get(i - 1), current = breakdown.get(i);
                if (!previous.label().equals(current.label())
                        || !Objects.equals(previous.rollSource(), current.rollSource())) continue;
                List<Integer> faces = new ArrayList<>(previous.rolls());
                faces.addAll(current.rolls());
                String expression = previous.expression() + (current.expression().startsWith("-") ? "" : "+")
                        + current.expression().replaceFirst("^\\+", "");
                breakdown.set(i - 1, new DiceRoller.Detail(previous.label(), expression, faces,
                        Math.addExact(previous.total(), current.total()), previous.rollSource()));
                breakdown.remove(i);
                breakdownNotes.get(i - 1).addAll(breakdownNotes.get(i));
                breakdownNotes.remove(i);
            }
        }
        int comboEntry = -1;
        if (breakdown != null && comboMarker != null)
            for (int i = 0; i < breakdown.size(); i++) if (breakdown.get(i) == comboMarker) comboEntry = i;
        return new ResolvedDice(result, breakdown, breakdownNotes, comboEntry);
    }

    /** A breakdown note label a damage request names (as a roll source note's label: 1 to 120 characters), or null. */
    private static String noteLabel(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) return null;
        String label = value.isTextual() ? value.asText().strip() : "";
        if (label.isEmpty() || label.length() > 120) throw new IllegalArgumentException("Invalid roll source note");
        return label;
    }

    private void completeRoll(OnlineClient client, JsonNode msg, ObjectNode out, String to, DiceRoller.Result result) {
        String invisibilityRef = invisibilityRollRef(client, msg);
        String label = msg.path("label").asText("").strip();
        if (!label.isEmpty()) {
            out.put("label", label.length() > 80 ? label.substring(0, 80) : label);
        }
        // Opaque hints that let the roller's own client attach buttons (Damage, rerolls) to the chat card.
        for (String hint : new String[]{"ref", "actorId", "source", "weapon"}) {
            String value = msg.path(hint).asText("").strip();
            if (!value.isEmpty()) {
                int maxLength = "source".equals(hint) ? 4096 : 80;
                out.put(hint, value.length() > maxLength ? value.substring(0, maxLength) : value);
            }
        }
        if ("duality".equals(msg.path("kind").asText("")) && result.expression().matches("^(?:2d12|1d(?:12|20)\\+1d(?:12|20))(?:[+-](?:\\d*d\\d+|\\d+))*$")) {
            out.put("kind", "duality");
            if (!List.of(out.path("source").asText("").split(",")).contains("reaction"))
                out.put("rewardClaimed", false);
            if (msg.path("difficulty").isInt()) {
                out.put("difficulty", msg.path("difficulty").asInt());
            }
        }
        try {
            // The roller's sheet-derived roll identity, which other characters' after-roll triggers read (automation v2, G2b).
            Campaign.Actor roller = campaign() == null ? null : campaign().actor(out.path("actorId").asText(""));
            String stored = roller == null || !client.playerId.equals(roller.getOwnerId()) ? null
                    : store.loadSheet(campaign().getId(), roller.getId());
            if (stored != null) out.set("rollIdentity", RollIdentity.derive(sheets().hydrateSheet(roller.getId(), stored), out, CharacterSheetRules.disabledActors(campaign()), campaign().getFear()));
        } catch (IOException | IllegalArgumentException e) {
            // An unreadable catalog file fails hydration with IllegalArgumentException; the roll is not posted.
            session.channels.sendTo(client.ctx, session.channels.error("Could not read the character sheet for this roll: " + e.getMessage()));
            return;
        }
        sessionRolls.add(rollKey(out.path("id").asLong(), out.path("ts").asLong()));
        try {
            boolean persisted = applyAutomaticFeatureTriggers(client, out);
            if (persisted && invisibilityRef != null) invisibilityRolls.put(invisibilityRef, out.deepCopy());
            session.chat.deliver(out, to, !persisted);
        } catch (IOException | IllegalArgumentException e) {
            sessionRolls.remove(rollKey(out.path("id").asLong(), out.path("ts").asLong()));
            session.channels.sendTo(client.ctx, session.channels.error("Could not apply the automatic feature: " + e.getMessage()));
        }
    }

    /**
     * The host's part of a posted roll (v2 only): the v2 effect lifecycle's events of the roll, a reloading
     * weapon's check, and the spend of a v2 Invisibility token is left to the roll's batch. Version-1 parts (DM effect uses, chat
     * benefits and host-paid action rolls of card actions, automatic rest uses, automatic feature triggers, {@code expendOn},
     * Spellcast success steps and effect ends) are not run; a roll that names a leftover version-1 source fails visibly
     * ({@link #requireCurrentTags}).
     */
    private boolean applyAutomaticFeatureTriggers(OnlineClient client, ObjectNode roll) throws IOException {
        synchronized (lock) {
            Campaign.Actor actor = campaign().actor(roll.path("actorId").asText());
            if (actor == null || !client.playerId.equals(actor.getOwnerId())) return false;
            ObjectNode sheet = sheets().storedSheet(actor.getId());
            List<String> tags = List.of(roll.path("source").asText("").split(","));
            requireCurrentTags(sheet, tags);
            boolean changed = false;
            if ("duality".equals(roll.path("kind").asText())) changed = applyReloading(sheet, roll);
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

    private boolean applyReloading(ObjectNode sheet, ObjectNode roll) {
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        String weaponName = roll.path("weapon").asText("");
        if (!tags.contains("attack") || tags.contains("reroll") || weaponName.isBlank()) return false;
        JsonNode weapon = null;
        for (JsonNode candidate : sheet.path("activeWeapons"))
            if (weaponName.equals(candidate.path("name").asText())) weapon = candidate;
        if (weapon == null) return false;
        // Reloading through SourceAutomation (the weapon's v2 passive reloading step).
        HostWeaponRules.Reloading reloading = HostWeaponRules.reloading(
                sheets().sourceAutomation("weapon:" + weaponName, weaponName, weapon.path("automation")), weapon, weaponFold(sheet));
        if (reloading == null) return false;
        for (JsonNode effect : sheet.path("effects"))
            if (weaponName.equals(effect.path("unloadedWeapon").asText()))
                throw new IllegalArgumentException(TextCatalog.sharedText("blocked.unloaded", Map.of("weapon", weaponName)));
        DiceRoller.Result check = DiceRoller.roll(reloading.dice(), config.maxDice(), diceRandom);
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
        return session.channels.sessionId + ":" + client.playerId + ":" + request.path("actorId").asText() + ":" + ref;
    }

    ObjectNode rollSource(JsonNode msg) {
        // The host's own roll breakdown writes an absent source as null, which a repeat of that roll sends back.
        if (!msg.hasNonNull("rollSource")) return null;
        JsonNode source = msg.path("rollSource");
        if (!source.isObject()) throw new IllegalArgumentException("Invalid roll source description");
        ObjectNode out = MAPPER.createObjectNode();
        for (String field : new String[]{"name", "text", "source"}) {
            JsonNode value = source.path(field);
            int limit = "text".equals(field) ? 16_000 : 240;
            if (!value.isTextual() || value.asText().length() > limit
                    || ("name".equals(field) && value.asText().isBlank())) {
                throw new IllegalArgumentException("Invalid roll source " + field + " (maximum " + limit + " characters)");
            }
            out.put(field, value.asText());
        }
        return out;
    }
}
