package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CompanionDeclarations;
import dmmt.online.automation.PassiveStatFold;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchChecks.*;
import static dmmt.online.BatchSources.*;
import static dmmt.online.BatchPostedRollOps.*;
import static dmmt.online.BatchRollOps.*;

/**
 * Batch operations on tracks, pools, Fear, counters, item quantities and source state.
 */
final class BatchResourceOps {
    private BatchResourceOps() { }

    /** A pool ID, a Copycat borrowed card's prefixed pool ID, or a mirror {@code source:<actor>:<pool>} of another character's pool. */
    private static final Pattern POOL_KEY = Pattern.compile(
            "(?:Copycat/[^/]{1,240}/)?[A-Za-z0-9_-]{1,128}|source:[A-Za-z0-9_-]{1,200}:[A-Za-z0-9_-]{1,128}");

    private static final Set<String> RESET_PERIODS = Set.of("rest", "shortRest", "longRest", "scene", "session");

    /** The inviting character tracks a claim {@code change} may mark or gain; the validator checks the same set. */
    static final Set<String> CLAIM_SOURCE_TRACKS = Set.of("hp", "stress", "armor", "hope");

    private static void validateResourceOp(JsonNode op, String type, Map<String, ObjectNode> sheets,
                                           Map<String, SourceMeta> metadata, Map<String, Double> sourceResources,
                                           Set<String> changed, String actorId, int fear, Set<String> disabledActors,
                                           String workflowSource, String claimSource, List<InviterGain> inviterGains) {
        if (type.equals("spend"))
            closed(op, Set.of("type", "resource", "amount", "before", "after"),
                    Set.of("type", "resource", "amount", "before", "after"));
        else
            closed(op, Set.of("type", "resource", "operation", "requested", "amount", "before", "after"),
                    Set.of("type", "resource", "operation", "requested", "amount", "before", "after"));
        JsonNode ref = object(op.path("resource"), "resource").path("resource");
        if (!ref.isObject()) reject(400, "Invalid resource reference.", actorId);
        String targetActor = text(ref.path("actor"), "resource actor", 1, 200);
        ObjectNode sheet = targetSheet(sheets, targetActor, actorId);
        String target;
        boolean track;
        boolean pool = false;
        if (ref.has("track")) {
            closed(ref, Set.of("actor", "track"), Set.of("actor", "track"));
            target = oneOf(ref.path("track"), "track", Set.of("hp", "stress", "hope", "armor", "scars", "permanentHp", "gold",
                    "companionStress"), actorId);
            track = true;
        } else if (ref.has("pool")) {
            // A shared pool: the character-level value in the sheet's resources map, keyed by pool ID or by
            // a Copycat borrowed card's prefixed pool ID.
            closed(ref, Set.of("actor", "pool"), Set.of("actor", "pool"));
            target = text(ref.path("pool"), "pool", 1, 300);
            if (!POOL_KEY.matcher(target).matches() || Set.of("__proto__", "prototype", "constructor").contains(target))
                reject(400, "Invalid shared pool key.", actorId);
            if (!targetActor.equals(actorId)) reject(400, "A workflow can only change the acting character's shared pools.", actorId);
            track = false;
            pool = true;
        } else {
            closed(ref, Set.of("actor", "source", "resource"), Set.of("actor", "source", "resource"));
            String key = text(ref.path("source"), "resource source", 1, 300);
            validateSourceOwner(sheets, key, metadata, actorId);
            target = localId(ref.path("resource"), "resource", actorId);
            track = false;
        }
        double before = finiteNumber(op.path("before"), "resource before", actorId);
        finiteNumber(op.path("after"), "resource after", actorId);
        double amount = finiteNumber(op.path(type.equals("spend") ? "amount" : "requested"), "resource amount", actorId);
        if (amount < 0 || amount > 1_000_000) reject(400, "Resource amount must be from 0 to 1000000.", actorId);
        String resourceKey = targetActor + ":" + (track ? "track:" : pool ? "pool:" : "source:") + target
                + (track || pool ? "" : ":" + ref.path("source").asText());
        double current;
        double maximum;
        boolean corePool = track && (target.equals("scars") || target.equals("permanentHp"));
        if (corePool) {
            // Ownerless core pools: scars count against the Hope total, permanent HP against the HP slots.
            JsonNode value = sheet.path(target);
            current = value.isMissingNode() || value.isNull() ? 0 : finiteNumber(value, target + " value", actorId);
            maximum = target.equals("scars") ? DeathMoves.hopeTotal(sheet)
                    : finiteNumber(sheet.path("hp").path("slots"), "hp maximum", actorId);
            if (type.equals("spend")) reject(400, "Scars and permanently marked HP cannot pay a cost.", actorId);
            if (target.equals("permanentHp") && !"mark".equals(op.path("operation").asText()))
                reject(400, "Permanently marked HP can only be marked.", actorId);
        } else if (track && target.equals("companionStress")) {
            // The companion's Stress (the sheet's companion.stress), while a source declares a companion and it exists.
            JsonNode stress = sheet.path("companion").path("stress");
            if (CompanionDeclarations.rules(sheet) == null || !stress.isObject())
                reject(400, "This character has no companion.", actorId);
            current = finiteNumber(stress.path("on"), "companion Stress value", actorId);
            maximum = finiteNumber(stress.path("slots"), "companion Stress maximum", actorId);
        } else if (track && target.equals("gold")) {
            // Gold: the character's coins, an amount without a maximum (absent or null is 0).
            JsonNode value = sheet.path("gold");
            current = value.isMissingNode() || value.isNull() ? 0 : finiteNumber(value, "gold value", actorId);
            maximum = Double.POSITIVE_INFINITY;
        } else if (track) {
            String field = target.equals("armor") ? "armorTrack" : target;
            JsonNode value = sheet.path(field);
            current = finiteNumber(value.path("on"), field + " value", actorId);
            maximum = finiteNumber(value.path("slots"), field + " maximum", actorId);
        } else if (pool) {
            // Only a pool this character's runnable v2 sources declare or bind with write access, defined by an
            // active source, can change. Its value is the saved number, else the definition's initial value (an unusable
            // saved value rejects), and its capacity is the definition's maximum within its group's groupMax room. The
            // check reads the sheet as this batch has changed it so far.
            PassiveStatFold.PoolWrite write;
            try {
                write = CharacterSheetRules.poolWrite(sheet, fear, disabledActors, target, workflowSource);
            } catch (IllegalArgumentException e) {
                throw new Rejection(400, e.getMessage(), actorId);
            }
            current = sourceResources.getOrDefault(resourceKey, write.current());
            if (Math.abs(current) > 1_000_000) reject(400, "Shared pool values must be within +/-1000000.", actorId);
            maximum = write.capacity() == null ? Double.POSITIVE_INFINITY : write.capacity();
        } else {
            ObjectNode sourceSheet = sheetForSource(sheets, ref.path("source").asText(), actorId);
            JsonNode saved = sourceSheet.path("automationState").path("sources").path(ref.path("source").asText())
                    .path("resources").path(target);
            current = sourceResources.getOrDefault(resourceKey,
                    saved.isNumber() ? finiteNumber(saved, "saved resource value", actorId) : before);
            if (Math.abs(current) > 1_000_000) reject(400, "Source resource values must be within +/-1000000.", actorId);
            maximum = Double.POSITIVE_INFINITY;
        }
        // A claim's change of the inviting character is applied to its live sheet (the claimant staged it from the
        // invitation's snapshot, which later changes of the character leave behind): the caster's current sheet.
        boolean foreign = claimSource != null && !targetActor.equals(actorId) && targetActor.equals(claimSource);
        if (!foreign && Double.compare(current, before) != 0)
            reject(409, "The resource changed while this workflow was running. Reopen the action and try again.", actorId);
        boolean amountTrack = track && (target.equals("hope") || target.equals("gold"));
        double next;
        if (type.equals("spend")) {
            if (amountTrack || !track) {
                if (amount > current) reject(409, "There is not enough of this resource to pay the cost.", actorId);
                next = current - amount;
            } else {
                if (amount > maximum - current) reject(409, "There is not enough unmarked " + target + " to pay this cost.", actorId);
                next = current + amount;
            }
        } else {
            String operation = oneOf(op.path("operation"), "resource operation", Set.of("gain", "clear", "mark", "set"), actorId);
            if (operation.equals("gain") && track && !amountTrack
                    || operation.equals("mark") && amountTrack)
                reject(400, "That operation is not valid for this resource.", actorId);
            // As the browser runtime: marking a track (HP, Stress, Armor, scars, permanent HP) raises its marks; marking a
            // source resource subtracts from it. (Hope and gold cannot be marked, see above.)
            boolean lowers = operation.equals("clear") || operation.equals("mark") && !track;
            if (operation.equals("set")) {
                if (amount > maximum) reject(400, "The resource value exceeds its maximum.", actorId);
                next = amount;
            } else if (operation.equals("gain") && !track && maximum != Double.POSITIVE_INFINITY) {
                // As the browser runtime: a gain sets min(capacity, before + n), lowering a value above the capacity.
                next = Math.min(maximum, current + amount);
            } else {
                // A mark that does not fit the inviting character's track is refused, not capped: the claimant has paid for all of it.
                if (foreign && !lowers && !amountTrack && amount > Math.max(0, maximum - current))
                    reject(409, "The inviting character has only " + (long) Math.max(0, maximum - current) + " free " + target
                            + " to mark. Reopen the claim and try again.", actorId);
                // Clearing HP stops at the healing floor (permanently marked HP and locked HP), as the browser runtime does.
                double floor = track && target.equals("hp") && operation.equals("clear") ? Math.min(current, DeathMoves.hpHealingFloor(sheet)) : 0;
                next = lowers ? current - Math.min(amount, current - floor)
                        : current + Math.min(amount, Math.max(0, maximum - current));
            }
        }
        if (track) {
            if (!isWhole(before) || !isWhole(next) || next < 0 || next > maximum)
                reject(400, "Track values must be whole numbers within the track bounds.", actorId);
            if (target.equals("hp") && next < DeathMoves.hpHealingFloor(sheet))
                reject(400, "This action cannot clear HP below the character's locked HP.", actorId);
            if (!foreign) checkAfter(op.path("after"), next, "resource", actorId);
            else if (amountTrack && (int) (next - current) != (int) op.path("amount").asDouble())
                inviterGains.add(new InviterGain(target, type.equals("spend") ? "spend" : op.path("operation").asText(), (int) op.path("amount").asDouble(), (int) (next - current), -1));
            if (target.equals("gold")) {
                if (next > 1_000_000_000) reject(400, "Gold must be at most 1000000000 coins.", actorId);
                sheet.put("gold", (long) next);
            } else if (target.equals("scars")) {
                sheet.put("scars", (int) next);
            } else if (target.equals("companionStress")) {
                // A companion whose last Stress slot is marked becomes unavailable until the next long rest.
                ObjectNode companion = (ObjectNode) sheet.get("companion");
                ((ObjectNode) companion.get("stress")).put("on", (int) next);
                if (next >= companion.path("stress").path("slots").asDouble()) companion.put("unavailable", true);
            } else if (target.equals("permanentHp")) {
                // Permanently marking HP also marks that many HP, never beyond the HP slots.
                sheet.put("permanentHp", (int) next);
                if (sheet.path("hp") instanceof ObjectNode hp)
                    hp.put("on", (int) Math.min(hp.path("slots").asInt(), hp.path("on").asInt() + Math.max(0, next - current)));
            } else {
                ObjectNode trackNode = (ObjectNode) sheet.path(target.equals("armor") ? "armorTrack" : target);
                trackNode.put("on", (int) next);
            }
            // The death-state follow-up: scars cross out Hope slots, the HP floor holds, and
            // unconscious/spectral effects end (setting spectralBlocked) when the HP they need is gone.
            if (target.equals("hp") || target.equals("scars") || target.equals("permanentHp")) DeathMoves.sync(sheet);
            changed.add(targetActor);
        } else if (pool) {
            checkAfter(op.path("after"), next, "resource", actorId);
            // Pool values are whole numbers from 0 to the pool's capacity, as the runtime stages them.
            if (!isWhole(before) || !isWhole(amount) || !isWhole(next) || next < 0 || next > maximum && next > current)
                reject(400, "Shared pool values must be whole numbers within the pool's maximum and group room.", actorId);
            sourceResources.put(resourceKey, next);
            ObjectNode resources = sheet.path("resources") instanceof ObjectNode existing ? existing : sheet.putObject("resources");
            if (!resources.has(target) && resources.size() >= 5000) reject(400, "The character holds too many resources.", actorId);
            resources.put(target, next);
            changed.add(targetActor);
        } else {
            checkAfter(op.path("after"), next, "resource", actorId);
            sourceResources.put(resourceKey, next);
            String source = ref.path("source").asText();
            ObjectNode sourceSheet = sheetForSource(sheets, source, actorId);
            ObjectNode record = sourceRecord(sourceSheet, source, metadata, actorId);
            ObjectNode resources = map(record, "resources", actorId);
            putBounded(resources, target, MAPPER.getNodeFactory().numberNode(next), actorId, "resource");
            changed.add(ownerActor(sheets, sourceSheet));
        }
    }

    /**
     * A workflow's {@code change clear} of ANOTHER character's Armor track (a target action) runs that character's equipped
     * armor's {@code armor.cleared} rules on the host, on its sheet in this batch (the browser stages only the acting character's,
     * {@code Execution.armorCleared} in runtime.ts, since it holds no other character's sources). The rule's condition reads the
     * requested and the cleared slots of the applied operation (checked against the live sheet by validateResourceOp); its literal
     * track changes apply in place, and their report lines (prefixed with the character's name) join the batch's
     * reports. A condition the host cannot evaluate refuses the batch.
     */
    private static List<String> targetArmorCleared(JsonNode op, String type, Map<String, ObjectNode> sheets, String actorId, int fear,
                                                   Set<String> disabledActors) {
        JsonNode ref = op.path("resource").path("resource");
        if (!"change".equals(type) || !"clear".equals(op.path("operation").asText()) || !"armor".equals(ref.path("track").asText())) return List.of();
        String target = ref.path("actor").asText();
        if (target.equals(actorId) || !sheets.containsKey(target)) return List.of();
        ObjectNode sheet = sheets.get(target);
        int requested = (int) op.path("requested").asDouble();
        int cleared = (int) (op.path("before").asDouble() - op.path("after").asDouble());
        List<JsonNode> steps;
        try {
            steps = ArmorFeatureRules.armorClearedSteps(sheet, requested, cleared, fear, disabledActors == null ? Set.of() : disabledActors);
        } catch (IllegalArgumentException e) {
            throw new Rejection(400, e.getMessage(), actorId);
        }
        List<String> lines = new ArrayList<>();
        String label = ArmorFeatureRules.reportLabel(sheet);
        String name = sheet.path("name").asText("");
        for (JsonNode step : steps) {
            String line = ArmorFeatureRules.applyLiteralTrackChange(sheet, step, label);
            lines.add(name.isBlank() ? line : TextTemplates.otherActorLine(name, line));
        }
        return lines;
    }

    static void changeTrack(JsonNode op, String type, BatchOpContext c) {
        // Pool and state writes are checked from the running source of the operation's own run.
        int gainsBefore = c.inviterGains.size();
        validateResourceOp(op, type, c.sheets, c.sourceMetadata, c.sourceResources, c.changed, c.actorId, c.fear, c.disabledActors, c.run.source(),
                c.claim == null ? null : c.claim.sourceActorId(), c.inviterGains);
        for (int g = gainsBefore; g < c.inviterGains.size(); g++) c.inviterGains.set(g, c.inviterGains.get(g).at(c.index));
        if (c.claim == null) c.reports.addAll(targetArmorCleared(op, type, c.sheets, c.actorId, c.fear, c.disabledActors));
    }

    static void changeFear(JsonNode op, String type, BatchOpContext c) {
        closed(op, Set.of("type", "operation", "requested", "before", "after"),
                Set.of("type", "operation", "requested", "before", "after"));
        // The GM's Fear is shared state other players change all the time, so a gain or clear applies to the
        // live pool (it gives Fear up to the maximum and refuses to remove more Fear than the pool
        // holds), instead of requiring the pool the browser read. `before` and `after` are the browser's view only.
        int before = boundedInt(op.path("before"), "Fear before", 0, Campaign.MAX_FEAR, c.actorId);
        int amount = boundedInt(op.path("requested"), "Fear amount", 0, 1000000, c.actorId);
        String action = oneOf(op.path("operation"), "operation", Set.of("gain", "clear", "set"), c.actorId);
        if (action.equals("set") && amount > Campaign.MAX_FEAR)
            reject(400, "Fear cannot exceed " + Campaign.MAX_FEAR + ".", c.actorId);
        if (action.equals("clear") && amount > c.fear)
            reject(409, "The GM has only " + c.fear + " Fear now. Reopen the action and try again.", c.actorId);
        int expected = action.equals("set") ? amount
                : action.equals("gain") ? Math.min(Campaign.MAX_FEAR, before + amount) : Math.max(0, before - amount);
        // The browser's own result must still follow from the pool it read.
        checkAfter(op.path("after"), expected, "Fear", c.actorId);
        c.fear = action.equals("set") ? amount
                : action.equals("gain") ? Math.min(Campaign.MAX_FEAR, c.fear + amount) : c.fear - amount;
    }

    static void use(JsonNode op, String type, BatchOpContext c) {
        closed(op, Set.of("type", "source", "counter", "used", "max", "per"),
                Set.of("type", "source", "counter", "used", "max", "per"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        String counter = localId(op.path("counter"), "counter", c.actorId);
        int used = boundedInt(op.path("used"), "counter used", 1, 1000000, c.actorId);
        int max = boundedInt(op.path("max"), "counter maximum", 0, 1000000, c.actorId);
        String per = oneOf(op.path("per"), "counter reset", RESET_PERIODS, c.actorId);
        ObjectNode sheet = sheetForSource(c.sheets, key, c.actorId);
        ObjectNode record = sourceRecord(sheet, key, c.sourceMetadata, c.actorId);
        ObjectNode counters = map(record, "counters", c.actorId);
        JsonNode previous = counters.get(counter);
        int prior = previous == null ? 0 : boundedInt(previous.path("used"), "saved counter use", 0, 1000000, c.actorId);
        if (used != prior + 1 || used > max)
            reject(409, "The source counter changed or is exhausted. Reopen the action and try again.", c.actorId);
        putBounded(counters, counter, MAPPER.createObjectNode().put("used", used).put("per", per), c.actorId, "counter");
        c.changed.add(ownerActor(c.sheets, sheet));
    }

    static void consumeItem(JsonNode op, String type, BatchOpContext c) {
        closed(op, Set.of("type", "source", "amount", "before", "after"),
                Set.of("type", "source", "amount", "before", "after"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        int amount = boundedInt(op.path("amount"), "item amount", 1, 1000000, c.actorId);
        int before = boundedInt(op.path("before"), "item quantity", 0, 1000000, c.actorId);
        int after = boundedInt(op.path("after"), "item quantity", 0, 1000000, c.actorId);
        ObjectNode sheet = sheetForSource(c.sheets, key, c.actorId);
        ObjectNode row = findRow(sheet, key);
        if (row == null || !key.equals(row.path("instanceId").asText()))
            reject(400, "The item source is no longer on the character sheet.", c.actorId);
        int actual = boundedInt(row.path("qty"), "saved item quantity", 0, 1000000, c.actorId);
        if (actual != before) reject(409, "The item quantity changed. Reopen the action and try again.", c.actorId);
        if (after != before - amount) reject(400, "Item consumption result is invalid.", c.actorId);
        row.put("qty", after);
        if (after == 0) c.emptied.add(new Object[] {sheet, row});
        sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong(0) + 1);
        c.changed.add(ownerActor(c.sheets, sheet));
        c.stockChanged.add(ownerActor(c.sheets, sheet));
    }

    static void setState(JsonNode op, String type, BatchOpContext c) {
        boolean clear = op.has("clear");
        // {clear: true} removes the value of an optional state instead of setting one.
        if (clear) closed(op, Set.of("type", "source", "state", "clear"), Set.of("type", "source", "state", "clear"));
        else closed(op, Set.of("type", "source", "state", "value"), Set.of("type", "source", "state", "value"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        String id = localId(op.path("state"), "state", c.actorId);
        ObjectNode sheet = sheetForSource(c.sheets, key, c.actorId);
        ObjectNode record = sourceRecord(sheet, key, c.sourceMetadata, c.actorId);
        ObjectNode states = map(record, "state", c.actorId);
        if (clear && (!op.path("clear").isBoolean() || !op.path("clear").booleanValue()))
            reject(400, "A state clear must be {\"clear\": true}.", c.actorId);
        // Only the workflow's own runnable v2 source writes its declared state, with the declared type;
        // clear only an optional state.
        try {
            CharacterSheetRules.stateWrite(sheet, c.fear, c.disabledActors, key, c.run.source(), id, clear, op.path("value"));
        } catch (IllegalArgumentException e) {
            throw new Rejection(400, e.getMessage(), c.actorId);
        }
        if (clear) {
            states.remove(id);
            c.changed.add(ownerActor(c.sheets, sheet));
            return;
        }
        validateStateValue(op.path("value"), "state value", c.actorId);
        if (!states.has(id) && states.size() >= 1000) reject(400, "A source holds at most 1000 state entries.", c.actorId);
        putBounded(states, id, op.path("value").deepCopy(), c.actorId, "state");
        c.changed.add(ownerActor(c.sheets, sheet));
    }
}
