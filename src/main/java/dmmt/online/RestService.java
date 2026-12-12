package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.Rules;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

/**
 * Rest and downtime: rest moves with their allies, foraging and crafting, the rest report in chat and its rerollable
 * dice.
 *
 * <p>Locking: no state of its own; the rest handlers hold the shared lock.
 */
final class RestService extends SessionService {
    private static final List<String> REST_EVENTS = List.of("rest.started", "rest.move", "rest.completed", "rest.ended");
    /** The core downtime moves a pick can aim at another character ({@code picks[].ally}). */
    private static final List<String> ALLY_MOVES = List.of("tend", "repair", "tend-all", "repair-all");
    private static final List<String> FORAGED_ITEMS = List.of("foraged-food", "foraged-relic", "foraged-rune", "foraged-vial", "foraged-charm");

    RestService(ServerContext session) {
        super(session);
    }

    /**
     * The dice a rest's forage moves roll (a d6 per foraging card), thrown before the rest is committed; empty when it forages
     * nothing or its picks are refused when it is committed.
     */
    List<Integer> forageSides(Campaign.Actor actor, JsonNode request) {
        List<Integer> sides = new ArrayList<>();
        try {
            for (JsonNode card : sheets().storedSheet(actor.getId()).path("loadout")) {
                String key = "card:" + card.path("name").asText();
                for (String move : hostDowntimeMoves(key, card, "domain-cards", "forage", request.path("picks")).keySet()) {
                    long picks = StreamSupport.stream(request.path("picks").spliterator(), false)
                            .filter(pick -> !aimedAtAlly(pick) && move.equals(pick.path("move").asText())).count();
                    if (picks == 1) sides.add(6);
                }
            }
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
        return sides;
    }

    void resolveBoneValorRest(Campaign.Actor actor, JsonNode request, Random random) throws IOException {
        synchronized (lock) {
            ObjectNode before = sheets().storedSheet(actor.getId());
            if (!(request.path("sheet") instanceof ObjectNode next)) throw new IllegalArgumentException("Invalid rest sheet.");
            SplendorActions.preserveSave(next, before);
            String kind = request.path("kind").asText();
            if (!List.of("short", "long").contains(kind)) throw new IllegalArgumentException("Choose a short or long rest.");
            DmEffectProtection.validate(before, next, kind);
            if (next.path("featureRevision").asLong() != before.path("featureRevision").asLong())
                throw new IllegalArgumentException("The character changed. Reopen downtime.");
            String problem = CharacterSheetRules.problem(next, before, actor.isTestingCharacter(), campaign());
            if (problem != null) throw new IllegalArgumentException(problem);
            BoneValorRules.validateRest(before, next, request);
            sheets().refreshCatalogSheet(next);
            Map<String, ObjectNode> changed = new LinkedHashMap<>();
            changed.put(actor.getId(), next);
            List<String> report = new ArrayList<>();
            // As asText(default) did: a missing or null report gets the shared default.
            report.add(request.path("report").isMissingNode() || request.path("report").isNull()
                    ? TextCatalog.sharedText("rest.completed") : request.path("report").asText());
            // The operations the rest's v2 rules staged on other characters, applied to their saved sheets in this transaction.
            if (request.path("result").has("allies")) applyRestAllies(actor, before, next, request.path("result").path("allies"), changed, report);
            // The core moves aimed at other characters, applied to their saved sheets after the rules' operations (which are
            // checked against the saved sheets as the browser read them).
            Set<Integer> allyDice = applyAllyMoves(actor, before, request, changed, report);
            // Rest modifiers and passives of loadout cards outside v2 automation are not
            // run: their v2 rest rules stage their changes on other characters (applyRestAllies above).
            ObjectNode message = chat().chatMessage(actor.getOwnerId(), actor.getName(), null, String.join("\n", report));
            message.put("actorId", actor.getId());
            for (JsonNode card : before.path("loadout")) {
                String key = "card:" + card.path("name").asText();
                // A v2 downtime action's restConfig forage.
                for (String move : hostDowntimeMoves(key, card, "domain-cards", "forage", request.path("picks")).keySet()) {
                    long picks = StreamSupport.stream(request.path("picks").spliterator(), false)
                            .filter(pick -> !aimedAtAlly(pick) && move.equals(pick.path("move").asText())).count();
                    if (picks > 1) throw new IllegalArgumentException(TextCatalog.sharedText("rest.blocked.forageOnce"));
                    if (picks == 0) continue;
                    ensureForageCapacity(next, actor.getId());
                    DiceRoller.Result forage = DiceRoller.roll("1d6", config.maxDice(), random);
                    int face = forage.total();
                    // The forage lines are shared texts, named by the card that forages (its name, not a literal).
                    String forager = card.path("name").asText();
                    report.add(TextCatalog.sharedText("rest.forage.roll", Map.of("source", forager, "dice", "1d6", "result", face)));
                    if (face < 6) addForagedItem(next, actor.getId(), FORAGED_ITEMS.get(face - 1), report);
                    else {
                        ArrayNode choices = MAPPER.createArrayNode();
                        for (String id : FORAGED_ITEMS) {
                            JsonNode item = foragedItem(id);
                            String label = TextCatalog.sharedText("rest.forage.option", Map.of("source", forager, "item", item.path("name").asText()));
                            ObjectNode choice = choices.addObject().put("id", id).put("label", label)
                                    .put("sourceOnly", true).put("exclusiveClaim", true);
                            // The option's button and report title are explicit, as a claim rule's are.
                            choice.putObject("texts").put("chatButton", label).put("reportTitle", label);
                            choice.putArray("steps").addObject().put("op", "inventory").put("itemId", id);
                        }
                        claims().attachActionBenefits(message, actor, next, MAPPER.createObjectNode().put("allowSourceOwner", true), choices);
                        report.add(TextCatalog.sharedText("rest.forage.choose"));
                    }
                }
            }
            craftRecipeConsumables(before, next, request.path("picks"), report);
            // A v2 downtime action's restConfig brew: the host takes the ingredients and starts the potion's countdown.
            JsonNode picks = request.path("picks");
            PotionService.Started brewed = potions().startBrew(actor, before, next, kind, picks, report, changed,
                    row -> hostDowntimeMoves("item:" + row.path("name").asText(), row,
                            "consumable".equals(row.path("type").asText()) ? "consumables" : "items", "brew", picks));
            message.put("text", String.join("\n", report));
            // The items the report's lines name (a downtime table's item outcomes), as links the resting player claims. The
            // report's first two lines are its title and subtitle (formatRestReport).
            ArrayNode itemLinks = itemLinks().reportLinks(request.path("result").path("items"), message.path("text").asText(), 2);
            if (itemLinks != null) message.set("itemLinks", itemLinks);
            if ("short".equals(kind) && request.path("result").path("dice").isArray()) {
                // The dice of moves aimed at other characters were applied here and are not offered for a reroll.
                ArrayNode dice = MAPPER.createArrayNode();
                for (int i = 0; i < request.path("result").path("dice").size(); i++)
                    if (!allyDice.contains(i)) dice.add(request.path("result").path("dice").get(i));
                message.set("restDice", dice);
            }
            PotionService.CampaignChange started = brewed == null ? null : potions().withStarted(brewed);
            commits().commitFeatureSheets(changed, message, true, started);
            if (started != null) potions().published(started);
            dice().sessionRolls.add(DiceService.rollKey(message.path("id").asLong(), message.path("ts").asLong()));
            for (var entry : changed.entrySet()) commits().sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
            chat().deliver(message, null, false);
        }
    }

    /**
     * The operations the rest's v2 rules staged on other characters ({@code result.allies}:
     * per rule run its source, rule and operations, as the runtime records them), applied to those characters' saved sheets in the
     * rest's transaction through {@link AutomationBatch}, which refuses a change staged from a stale copy (409). Each run's rule must be
     * a rest rule (a rule on a rest event, or a downtime action) of a source of the resting character that declares the step with a
     * {@code target}; an operation on the resting character itself is refused (the rest's own changes are in its sheet). A v2
     * armor's {@code armor.cleared} rules run in the batch.
     */
    private void applyRestAllies(Campaign.Actor actor, ObjectNode before, ObjectNode next, JsonNode allies, Map<String, ObjectNode> changed,
                                 List<String> report) throws IOException {
        String actorId = actor.getId();
        if (!allies.isArray() || allies.isEmpty() || allies.size() > AutomationBatch.MAX_RUNS)
            throw new AutomationBatch.Rejection(400, "Invalid rest operations on other characters.", actorId);
        ArrayNode operations = MAPPER.createArrayNode();
        ArrayNode runs = MAPPER.createArrayNode();
        ObjectNode sources = MAPPER.createObjectNode();
        JsonNode saved = next.path("automationState").path("sources");
        for (JsonNode run : allies) {
            String key = run.path("source").asText("");
            String ruleId = run.path("rule").asText("");
            String name = run.path("name").asText("");
            JsonNode ops = run.path("operations");
            if (key.isBlank() || ruleId.isBlank() || !ops.isArray() || ops.isEmpty())
                throw new AutomationBatch.Rejection(400, "Invalid rest operations on other characters.", actorId);
            SourceAutomation.V2 rules = batches().batchSourceRules(before, key, name);
            JsonNode rule = null;
            if (rules != null)
                for (SourceAutomation.Rule candidate : rules.rules()) {
                    JsonNode trigger = candidate.node().path("trigger");
                    boolean restRule = "event".equals(trigger.path("type").asText()) && REST_EVENTS.contains(trigger.path("event").asText())
                            || "action".equals(trigger.path("type").asText()) && "downtime".equals(trigger.path("timing").asText());
                    if (candidate.id().equals(ruleId) && restRule) rule = candidate.node();
                }
            if (rule == null) throw new AutomationBatch.Rejection(403, "This rule cannot change other characters during a rest.", actorId);
            for (JsonNode op : ops) {
                String type = op.path("type").asText("");
                String target = "change".equals(type) ? op.path("resource").path("resource").path("actor").asText("") : op.path("holder").asText("");
                boolean declared = "change".equals(type) ? targetedStep(rule.path("steps"), "change")
                        : ("applyEffect".equals(type) || "removeEffect".equals(type)) && targetedStep(rule.path("steps"), "applyEffect");
                if (!declared) throw new AutomationBatch.Rejection(403, "This rule cannot change other characters that way during a rest.", actorId);
                if (target.isBlank() || target.equals(actorId) || target.startsWith("entity:"))
                    throw new AutomationBatch.Rejection(400, "A rest's own changes are in its sheet; its operations act on other characters only.", actorId);
                operations.add(op);
            }
            // A run names its rule's label (required), never its ID.
            String label = run.path("label").asText("").strip();
            if (label.isEmpty()) throw new AutomationBatch.Rejection(400, "A rest run needs its rule's label.", actorId);
            runs.addObject().put("source", key).put("rule", ruleId).put("operations", ops.size())
                    .put("label", label.substring(0, Math.min(240, label.length())));
            if (!sources.has(key)) {
                ObjectNode declaration = sources.putObject(key);
                declaration.set("expected", saved.has(key) ? saved.get(key).deepCopy() : MAPPER.nullNode());
                declaration.put("kind", run.path("kind").asText("")).put("name", name);
            }
        }
        ObjectNode batch = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId);
        String first = runs.get(0).path("source").asText();
        batch.putObject("source").put("key", first).put("name", sources.path(first).path("name").asText());
        batch.put("rule", runs.get(0).path("rule").asText());
        // The batch's required label, its runs' rule labels joined as the browser joins a multi-run request's.
        List<String> labels = new ArrayList<>();
        runs.forEach(run -> labels.add(run.path("label").asText()));
        String joined = String.join(", ", labels);
        batch.put("label", joined.substring(0, Math.min(240, joined.length())));
        batch.set("sources", sources);
        batch.set("operations", operations);
        batch.set("runs", runs);
        batch.putArray("reports");
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put(actorId, next);
        for (String targetId : batches().automationBatchTargetIds(batch)) {
            if (sheets.containsKey(targetId)) continue;
            Campaign.Actor target = campaign().actor(targetId);
            if (target == null || target.isDisabled() || !sheets().hasPlayerSheet(target))
                throw new AutomationBatch.Rejection(403, "Choose an active character with a saved sheet.", actorId);
            sheets.put(targetId, changed.containsKey(targetId) ? changed.get(targetId) : sheets().storedSheet(targetId));
        }
        AutomationBatch.Result result = AutomationBatch.apply(batch, actorId, sheets, campaign().getFear(), null,
                CharacterSheetRules.disabledActors(campaign()), (card, spell) -> false,
                key -> batches().batchSourceRules(next, key, sources.path(key).path("name").asText("")));
        // A rest move adds items through its restConfig (craft, forage, brew), not gainItem.
        if (!result.gainedItems().isEmpty())
            throw new AutomationBatch.Rejection(400, "A rest move cannot add an item with gainItem.", actorId);
        for (var entry : sheets.entrySet())
            if (!entry.getKey().equals(actorId) && result.changedActors().contains(entry.getKey())) changed.put(entry.getKey(), entry.getValue());
        // The batch already ran a v2 armor's armor.cleared rules for each cleared ally (their lines are its reports).
        report.addAll(result.reports());
    }

    /** The other character a pick aims its move at ({@code ally}, an actor ID), or null; a boolean {@code ally} names none. */
    static String allyTarget(JsonNode pick) {
        JsonNode ally = pick.path("ally");
        return ally.isTextual() && !ally.asText().isBlank() ? ally.asText() : null;
    }

    /** Whether a pick is aimed at another character: an actor ID, or the boolean form of a report-only ally move. */
    private static boolean aimedAtAlly(JsonNode pick) {
        return pick.path("ally").asBoolean() || allyTarget(pick) != null;
    }

    /**
     * The core downtime moves aimed at other characters ({@code picks[].ally}, an actor ID, with the browser's
     * {@code result.allyMoves}): Tend to Wounds and Repair Armor clear what the move's recorded 1d4+Tier die and bonus ask
     * ({@code amount}), the "all" moves every marked one, on the target's saved sheet, HP down to its healing floor. The target must
     * be another active character with a saved sheet. Each move's report line is restated with what it cleared. Returns the
     * indexes of the dice these moves used.
     */
    private Set<Integer> applyAllyMoves(Campaign.Actor actor, ObjectNode before, JsonNode request, Map<String, ObjectNode> changed,
                                        List<String> report) throws IOException {
        List<JsonNode> moves = new ArrayList<>();
        request.path("result").path("allyMoves").forEach(moves::add);
        Set<Integer> dice = new HashSet<>();
        int tier = Rules.tier(before.path("level").asDouble(1));
        for (JsonNode pick : request.path("picks")) {
            String target = allyTarget(pick);
            if (target == null) continue;
            String move = pick.path("move").asText();
            if (!ALLY_MOVES.contains(move)) throw new IllegalArgumentException("This downtime move cannot be aimed at another character.");
            Campaign.Actor ally = campaign().actor(target);
            if (target.equals(actor.getId()) || ally == null || ally.isDisabled() || !sheets().hasPlayerSheet(ally))
                throw new IllegalArgumentException(TextCatalog.sharedText("rest.ally.unavailable"));
            JsonNode entry = moves.stream().filter(item -> move.equals(item.path("move").asText()) && target.equals(item.path("target").asText()))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("Invalid rest move on another character."));
            moves.remove(entry);
            ObjectNode sheet = changed.containsKey(target) ? changed.get(target) : sheets().storedSheet(target);
            int cleared = switch (move) {
                case "tend", "repair" -> {
                    int amount = allyMoveAmount(request.path("result").path("dice"), entry, tier, dice);
                    yield "tend".equals(move) ? DeathMoves.clearHp(sheet, amount) : clearArmor(sheet, amount);
                }
                case "tend-all" -> DeathMoves.clearHp(sheet, SheetTrack.HP.slots(sheet));
                default -> clearArmor(sheet, SheetTrack.ARMOR.slots(sheet));
            };
            changed.put(target, sheet);
            restateAllyLine(report, entry, cleared);
        }
        if (!moves.isEmpty()) throw new IllegalArgumentException("Invalid rest move on another character.");
        return dice;
    }

    /** What a rolled move aimed at another character asks to clear: its die must be this rest's 1d4+Tier, used once. */
    private static int allyMoveAmount(JsonNode dice, JsonNode entry, int tier, Set<Integer> used) {
        JsonNode die = dice.path(entry.path("die").asInt(-1));
        int value = die.path("value").asInt(-1);
        if (!entry.path("die").isInt() || !die.isObject() || !("1d4+" + tier).equals(die.path("expression").asText())
                || !die.path("value").isInt() || value < 1 + tier || value > 4 + tier || !used.add(entry.path("die").asInt())
                || !entry.path("amount").isInt() || entry.path("amount").asInt() < 0 || entry.path("amount").asInt() > 100)
            throw new IllegalArgumentException("Invalid downtime die.");
        return entry.path("amount").asInt();
    }

    private static int clearArmor(ObjectNode sheet, int amount) {
        if (!(sheet.path("armorTrack") instanceof ObjectNode armor)) return 0;
        int cleared = Math.min(Math.max(0, amount), Math.max(0, armor.path("on").asInt()));
        armor.put("on", armor.path("on").asInt() - cleared);
        return cleared;
    }

    /**
     * Restates the report line of a move aimed at another character ({@code line}, an index into the report's lines) from its
     * {@code text} template with the amount it cleared; a line the report does not show (clipped) is added after it.
     */
    private static void restateAllyLine(List<String> report, JsonNode entry, int cleared) {
        JsonNode text = entry.path("text");
        if (!text.path("template").isTextual() || text.path("template").asText().length() > 1000 || !text.path("values").path("cleared").isTextual())
            throw new IllegalArgumentException("Invalid rest move on another character.");
        String template = text.path("template").asText();
        String shown = TextTemplates.format(template, Map.of("cleared", text.path("values").path("cleared").asText()));
        String applied = TextTemplates.format(template, Map.of("cleared", cleared));
        String[] lines = report.get(0).split("\n", -1);
        // The report's first two lines are its title and subtitle (formatRestReport).
        int line = entry.path("line").asInt(-1) + 2;
        if (entry.path("line").isInt() && line >= 2 && line < lines.length && lines[line].endsWith(shown)) {
            lines[line] = lines[line].substring(0, lines[line].length() - shown.length()) + applied;
            report.set(0, String.join("\n", lines));
        } else report.add(applied);
    }

    /** Whether {@code steps} (nested ones included) hold a step of {@code type} with a {@code target}. */
    private static boolean targetedStep(JsonNode steps, String type) {
        for (JsonNode step : steps) {
            if (type.equals(step.path("type").asText()) && step.has("target")) return true;
            for (String nested : List.of("then", "else", "steps"))
                if (step.path(nested).isArray() && targetedStep(step.path(nested), type)) return true;
        }
        return false;
    }

    /**
     * The downtime moves of a sheet row that the host resolves at the rest, keyed by the move ID the rest dialog sends
     * ({@code act:<key>|<action or rule ID>}): {@code craft} (the consumable a recipe crafts) or {@code forage} (a forage roll), named
     * in the top-level {@code restConfig} of a v2 downtime action rule. Only a source one of the rest's {@code picks} names is read; an
     * invalid v2 source or a leftover version-1 source named that way refuses the rest (it is not silently skipped).
     */
    private Map<String, JsonNode> hostDowntimeMoves(String key, JsonNode row, String defaultCategory, String field, JsonNode picks) {
        Map<String, JsonNode> moves = new LinkedHashMap<>();
        boolean named = false;
        for (JsonNode pick : picks) named |= pick.path("move").asText().startsWith("act:" + key + "|");
        if (!named) return moves;
        String name = row.path("name").asText();
        SourceAutomation source = sheets().sourceAutomation(key, name, row.path("automation")).requireCurrent(name);
        if (!source.isV2()) return moves;
        JsonNode linked = row.path("catalog").path("category");
        String category = linked.isTextual() && Set.of("ancestries", "armor", "classes", "communities", "consumables",
                "domain-cards", "items", "transformations", "weapons").contains(linked.asText()) ? linked.asText() : defaultCategory;
        for (SourceAutomation.Rule rule : source.v2(category, name.isBlank() ? "source" : name).rules("action")) {
            if (!"downtime".equals(rule.node().path("trigger").path("timing").asText())) continue;
            for (JsonNode step : rule.steps()) {
                if (!"restConfig".equals(step.path("type").asText())) continue;
                if (step.has(field)) moves.put("act:" + key + "|" + rule.id(), step.get(field));
                break;
            }
        }
        return moves;
    }

    private JsonNode foragedItem(String id) throws IOException {
        if (!FORAGED_ITEMS.contains(id)) throw new IllegalArgumentException(TextCatalog.sharedText("rest.blocked.forageItem"));
        JsonNode consumables = host.compendiumDirectory() == null ? null : sheets().catalogs().document("consumables");
        if (consumables == null) throw new IllegalArgumentException(TextCatalog.sharedText("rest.error.compendiumUnavailable"));
        for (JsonNode entry : consumables.path("entries"))
            if (id.equals(entry.path("id").asText())) return entry;
        throw new IllegalArgumentException(TextCatalog.sharedText("rest.blocked.forageMissing"));
    }

    private void ensureForageCapacity(ObjectNode sheet, String actorId) throws IOException {
        int carried = 0;
        for (Campaign.Actor actor : campaign().getActors()) {
            if (!sheets().hasPlayerSheet(actor)) continue;
            JsonNode inventory = (actorId.equals(actor.getId()) ? sheet : sheets().storedSheet(actor.getId())).path("inventory");
            for (JsonNode item : inventory)
                // A foraged consumable by its flag or its catalog id, not by its shown name.
                if (item.path("foraged").asBoolean() || FORAGED_ITEMS.contains(item.path("catalog").path("id").asText()))
                    carried = Math.addExact(carried, Math.max(0, item.path("qty").asInt()));
        }
        if (carried >= 5) throw new IllegalArgumentException(TextCatalog.sharedText("rest.blocked.forageCarry"));
    }

    void addForagedItem(ObjectNode sheet, String actorId, String id, List<String> report) throws IOException {
        ensureForageCapacity(sheet, actorId);
        addCatalogConsumable(sheet, foragedItem(id), true, report);
    }

    /** Recipe downtime moves (`downtime.craft`): adds the crafted catalog consumable, respecting the per-item cap of 5. */
    private void craftRecipeConsumables(ObjectNode before, ObjectNode next, JsonNode picks, List<String> report) throws IOException {
        for (JsonNode recipe : before.path("inventory")) {
            if (recipe.path("custom").asBoolean() || recipe.path("qty").asInt() < 1) continue;
            String name = recipe.path("name").asText();
            String key = "item:" + name;
            // A v2 downtime action's restConfig craft.
            for (Map.Entry<String, JsonNode> crafted : hostDowntimeMoves(key, recipe, "consumable".equals(recipe.path("type").asText()) ? "consumables" : "items", "craft", picks).entrySet()) {
                String craft = crafted.getValue().asText("");
                if (craft.isBlank()) continue;
                String move = crafted.getKey();
                for (JsonNode pick : picks) {
                    if (aimedAtAlly(pick) || !move.equals(pick.path("move").asText())) continue;
                    JsonNode entry = consumableEntry(craft);
                    int carried = 0;
                    for (JsonNode item : next.path("inventory"))
                        if (!item.path("custom").asBoolean() && "consumable".equals(item.path("type").asText())
                                && entry.path("name").asText().equals(item.path("name").asText())) carried += Math.max(0, item.path("qty").asInt());
                    if (carried >= 5)
                        throw new IllegalArgumentException("You already carry 5 " + entry.path("name").asText() + ". Use or remove one before crafting.");
                    report.add(TextCatalog.sharedText("rest.crafted", Map.of("source", name, "item", entry.path("name").asText())));
                    addCatalogConsumable(next, entry, false, report);
                }
            }
        }
    }

    private JsonNode consumableEntry(String id) throws IOException {
        JsonNode consumables = sheets().catalogs().document("consumables");
        if (consumables != null) for (JsonNode entry : consumables.path("entries"))
            if (id.equals(entry.path("id").asText())) return entry;
        throw new IllegalArgumentException(TextCatalog.sharedText("rest.error.craftedMissing"));
    }

    private void addCatalogConsumable(ObjectNode sheet, JsonNode entry, boolean foraged, List<String> report) {
        ObjectNode item = MAPPER.createObjectNode().put("name", entry.path("name").asText())
                .put("qty", 1).put("type", "consumable").put("note", entry.path("text").asText());
        if (foraged) item.put("foraged", true);
        else item.put("capped", true);
        if (entry.hasNonNull("image")) item.set("image", entry.get("image").deepCopy());
        item.set("automation", entry.path("automation").deepCopy());
        ObjectNode identity = ChatCards.identity(item);
        identity.remove(List.of("foraged", "capped", "image"));
        ObjectNode stack = null;
        for (JsonNode existing : sheet.withArray("inventory")) {
            if (!(existing instanceof ObjectNode object) || object.path("name").asText("").isBlank()) continue;
            ObjectNode existingIdentity = ChatCards.identity(object);
            existingIdentity.remove(List.of("catalog", "foraged", "capped", "image"));
            if (existingIdentity.equals(identity)) {
                stack = object;
                break;
            }
        }
        if (stack == null) sheet.withArray("inventory").add(item);
        else {
            stack.put("qty", Math.addExact(Math.max(0, stack.path("qty").asInt(1)), 1));
            if (foraged) stack.put("foraged", true);
        }
        sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong() + 1);
        report.add(TextCatalog.sharedText("rest.inventoryAdded", Map.of("item", entry.path("name").asText())));
    }

    /** A public short-rest report of this hosting session (the report a rest die reroll edits), from the stored history. */
    ObjectNode restReport(long id, long ts) throws IOException {
        if (!dice().sessionRolls.contains(DiceService.rollKey(id, ts))) throw new IllegalArgumentException("That rest is not from this hosting session.");
        JsonNode entry = store.historyEntry(campaign().getId(), id, ts);
        ObjectNode message = entry instanceof ObjectNode object && "chat".equals(entry.path("type").asText()) ? object : null;
        if (message == null || !ChatReportMarkers.isShortRestReport(message.path("text").asText()) || message.has("toId"))
            throw new IllegalArgumentException("Choose a public short-rest report.");
        return message;
    }

    /** A die of a rest report that was not rerolled yet. */
    static ObjectNode restDie(ObjectNode message, int index) {
        if (index < 0 || !(message.path("restDice").path(index) instanceof ObjectNode die))
            throw new IllegalArgumentException("Choose a downtime die on that report.");
        if (die.path("used").asBoolean()) throw new IllegalArgumentException("That downtime die was already rerolled.");
        return die;
    }

    /** The resting character of a rest report. */
    Campaign.Actor restRecipient(ObjectNode message) {
        Campaign.Actor recipient = campaign().actor(message.path("actorId").asText());
        if (recipient == null || recipient.isDisabled()) throw new IllegalArgumentException("The resting character is disabled or no longer exists.");
        return recipient;
    }

    /**
     * Applies a rerolled rest die ({@code rerollRestDie}): the higher of its value and
     * {@code rolled} is kept, the recipient's track the die cleared ({@code recipientSheet}, when it has a resource) clears what the
     * kept value adds within the die's recovery and the recoverable track, the report's line shows both results and who rerolled, and
     * the die is marked used. Returns the action report lines.
     */
    static List<String> applyRestDieReroll(ObjectNode message, ObjectNode die, int rolled, Campaign.Actor recipient,
                                                   ObjectNode recipientSheet, String featureName, String rollerName) {
        int previous = die.path("value").asInt();
        int kept = Math.max(previous, rolled);
        int improvement = kept - previous;
        String[] lines = message.path("text").asText().split("\n", -1);
        int line = die.path("line").asInt() + 2;
        if (line >= lines.length) throw new IllegalArgumentException("That downtime die is not visible on the report.");
        // A die with its structured line is restated from it; the text edits below are read only for the dice of reports
        // stored before (legacy, no "text").
        ObjectNode structured = die.get("text") instanceof ObjectNode text ? restDieText(text) : null;
        String prefix = null;
        if (structured != null) {
            String shown = restDieLine(structured);
            if (!lines[line].endsWith(shown)) throw new IllegalArgumentException("That downtime die is not visible on the report.");
            prefix = lines[line].substring(0, lines[line].length() - shown.length());
        }
        ObjectNode values = structured == null ? null : (ObjectNode) structured.get("values");
        int applied = improvement;
        if (die.has("resource")) {
            ObjectNode track = FeatureSteps.requireTrack(recipientSheet, die.path("resource").asText());
            int recoverable = "hp".equals(die.path("resource").asText())
                    ? DeathMoves.recoverableHp(recipientSheet) : Math.max(0, track.path("on").asInt());
            applied = Math.min(improvement, Math.min(die.path("recovery").asInt(0), recoverable));
            track.put("on", track.path("on").asInt() - applied);
            die.put("recovery", Math.max(0, die.path("recovery").asInt() - applied));
            int beforeClear = die.path("cleared").asInt();
            if (values != null) {
                if (values.has("cleared")) values.put("cleared", String.valueOf(beforeClear + applied));
            } else lines[line] = lines[line].replaceFirst("(clears|cleared) " + beforeClear + "\\b", "$1 " + (beforeClear + applied));
            die.put("cleared", beforeClear + applied);
        } else if (improvement > 0) {
            if (values != null) {
                if (values.has("cleared")) values.put("cleared", String.valueOf(Integer.parseInt(values.path("cleared").asText()) + improvement));
            } else {
                var clears = Pattern.compile("clears (\\d+)").matcher(lines[line]);
                if (clears.find()) lines[line] = clears.replaceFirst("clears " + (Integer.parseInt(clears.group(1)) + improvement));
            }
        }
        String rerolled = previous + "/" + rolled + ", kept " + kept;
        if (values != null) {
            values.put("roll", rerolled);
            lines[line] = prefix + restDieLine(structured);
            die.set("text", structured);
        } else lines[line] = lines[line].replaceFirst(Pattern.quote(die.path("expression").asText() + " = " + previous) + "(?![\\d/])",
                Matcher.quoteReplacement(die.path("expression").asText() + " = " + rerolled));
        lines[line] += " (" + featureName + ": " + rollerName + ")";
        die.put("value", kept).put("used", true);
        message.put("text", String.join("\n", lines));
        List<String> report = new ArrayList<>();
        report.add(TextCatalog.sharedText("rest.reroll.report", Map.of("actor", recipient.getName(), "dice", die.path("expression").asText(),
                "before", previous, "rolled", rolled, "kept", kept)));
        if (die.has("resource")) {
            String resource = TextCatalog.sharedText(switch (die.path("resource").asText()) {
                case "hp" -> "rest.reroll.resource.hp";
                case "armor" -> "rest.reroll.resource.armor";
                default -> "rest.reroll.resource.stress";
            });
            report.add(applied > 0 ? TextCatalog.sharedText("rest.reroll.cleared", Map.of("actor", recipient.getName(), "amount", applied, "resource", resource))
                    : TextCatalog.sharedText("rest.reroll.clearedNone", Map.of("resource", resource)));
        } else if (improvement == 0) {
            report.add(TextCatalog.sharedText("rest.reroll.noImprovement"));
        }
        return report;
    }

    /**
     * A rest die's structured report line ({@code RestDieText} in rest.ts), checked and copied: a template of at most 1000
     * characters and its values {@code roll} (the die's shown result) and optional {@code cleared} (a whole number), or null.
     */
    static ObjectNode restDieText(JsonNode raw) {
        if (!(raw instanceof ObjectNode text) || !text.path("template").isTextual() || text.path("template").asText().length() > 1000
                || !(text.path("values") instanceof ObjectNode values)) return null;
        for (var entry : values.properties())
            if (!Set.of("roll", "cleared").contains(entry.getKey()) || !entry.getValue().isTextual()) return null;
        if (!values.path("roll").isTextual() || values.path("roll").asText().length() > 100
                || values.has("cleared") && !values.path("cleared").asText().matches("\\d{1,4}")) return null;
        ObjectNode copy = MAPPER.createObjectNode().put("template", text.path("template").asText());
        ObjectNode filled = copy.putObject("values").put("roll", values.path("roll").asText());
        if (values.has("cleared")) filled.put("cleared", values.path("cleared").asText());
        return copy;
    }

    /** The report line a rest die's structured line fills to. */
    static String restDieLine(ObjectNode text) {
        Map<String, Object> values = new LinkedHashMap<>();
        text.path("values").properties().forEach(entry -> values.put(entry.getKey(), entry.getValue().asText()));
        return TextTemplates.format(text.path("template").asText(), values);
    }
}
