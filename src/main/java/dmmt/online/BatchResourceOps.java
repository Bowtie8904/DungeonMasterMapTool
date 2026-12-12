package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CompanionDeclarations;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.text.TextTemplates;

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

    /**
     * One resource operation ({@code spend} or {@code change}) while it is checked and applied: the referenced resource (a
     * track, a shared pool or a source resource) on its sheet, its value and maximum, and the requested and resulting values.
     */
    private static final class ResourceChange {
        final JsonNode op;
        final String type;
        final String actorId;
        JsonNode ref;
        String targetActor;
        ObjectNode sheet;
        String target;
        boolean track;
        boolean pool;
        double before;
        double amount;
        String resourceKey;
        double current;
        double maximum;
        /** A claim's change of the inviting character, applied to its live sheet. */
        boolean foreign;
        /** Hope and gold: tracks whose value is an amount rather than marks. */
        boolean amountTrack;
        double next;

        ResourceChange(JsonNode op, String type, String actorId) {
            this.op = op;
            this.type = type;
            this.actorId = actorId;
        }

        boolean spend() {
            return type.equals("spend");
        }
    }

    private static void validateResourceOp(JsonNode op, String type, BatchOpContext c) {
        String actorId = c.actorId;
        ResourceChange change = new ResourceChange(op, type, actorId);
        resolveResource(change, c);
        change.before = finiteNumber(op.path("before"), "resource before", actorId);
        finiteNumber(op.path("after"), "resource after", actorId);
        change.amount = finiteNumber(op.path(change.spend() ? "amount" : "requested"), "resource amount", actorId);
        if (change.amount < 0 || change.amount > 1_000_000) reject(400, "Resource amount must be from 0 to 1000000.", actorId);
        change.resourceKey = change.targetActor + ":" + (change.track ? "track:" : change.pool ? "pool:" : "source:") + change.target
                + (change.track || change.pool ? "" : ":" + change.ref.path("source").asText());
        readCurrent(change, c);
        // A claim's change of the inviting character is applied to its live sheet (the claimant staged it from the
        // invitation's snapshot, which later changes of the character leave behind): the caster's current sheet.
        String claimSource = c.claim == null ? null : c.claim.sourceActorId();
        change.foreign = claimSource != null && !change.targetActor.equals(actorId) && change.targetActor.equals(claimSource);
        if (!change.foreign && Double.compare(change.current, change.before) != 0)
            reject(409, "The resource changed while this workflow was running. Reopen the action and try again.", actorId);
        change.amountTrack = change.track && (change.target.equals("hope") || change.target.equals("gold"));
        change.next = change.spend() ? spentValue(change) : changedValue(change);
        if (change.track) writeTrack(change, c);
        else if (change.pool) writePool(change, c);
        else writeSourceResource(change, c);
    }

    /** Reads the operation's resource reference: the target actor and sheet, and which track, pool or source resource it names. */
    private static void resolveResource(ResourceChange change, BatchOpContext c) {
        JsonNode op = change.op;
        String actorId = change.actorId;
        if (change.spend())
            closed(op, Set.of("type", "resource", "amount", "before", "after"),
                    Set.of("type", "resource", "amount", "before", "after"));
        else
            closed(op, Set.of("type", "resource", "operation", "requested", "amount", "before", "after"),
                    Set.of("type", "resource", "operation", "requested", "amount", "before", "after"));
        JsonNode ref = object(op.path("resource"), "resource").path("resource");
        if (!ref.isObject()) reject(400, "Invalid resource reference.", actorId);
        change.ref = ref;
        String targetActor = text(ref.path("actor"), "resource actor", 1, 200);
        change.targetActor = targetActor;
        change.sheet = targetSheet(c.sheets, targetActor, actorId);
        if (ref.has("track")) {
            closed(ref, Set.of("actor", "track"), Set.of("actor", "track"));
            change.target = oneOf(ref.path("track"), "track", Set.of("hp", "stress", "hope", "armor", "scars", "permanentHp", "gold",
                    "companionStress"), actorId);
            change.track = true;
        } else if (ref.has("pool")) {
            // A shared pool: the character-level value in the sheet's resources map, keyed by pool ID or by
            // a Copycat borrowed card's prefixed pool ID.
            closed(ref, Set.of("actor", "pool"), Set.of("actor", "pool"));
            String target = text(ref.path("pool"), "pool", 1, 300);
            if (!POOL_KEY.matcher(target).matches() || Set.of("__proto__", "prototype", "constructor").contains(target))
                reject(400, "Invalid shared pool key.", actorId);
            if (!targetActor.equals(actorId)) reject(400, "A workflow can only change the acting character's shared pools.", actorId);
            change.target = target;
            change.pool = true;
        } else {
            closed(ref, Set.of("actor", "source", "resource"), Set.of("actor", "source", "resource"));
            String key = text(ref.path("source"), "resource source", 1, 300);
            validateSourceOwner(c.sheets, key, c.sourceMetadata, actorId);
            change.target = localId(ref.path("resource"), "resource", actorId);
        }
    }

    /** Reads the resource's current value and maximum, as this batch has changed it so far. */
    private static void readCurrent(ResourceChange change, BatchOpContext c) {
        String actorId = change.actorId, target = change.target;
        ObjectNode sheet = change.sheet;
        boolean track = change.track;
        boolean corePool = track && (target.equals("scars") || target.equals("permanentHp"));
        if (corePool) {
            // Ownerless core pools: scars count against the Hope total, permanent HP against the HP slots.
            JsonNode value = sheet.path(target);
            change.current = value.isMissingNode() || value.isNull() ? 0 : finiteNumber(value, target + " value", actorId);
            change.maximum = target.equals("scars") ? DeathMoves.hopeTotal(sheet)
                    : finiteNumber(sheet.path("hp").path("slots"), "hp maximum", actorId);
            if (change.spend()) reject(400, "Scars and permanently marked HP cannot pay a cost.", actorId);
            if (target.equals("permanentHp") && !"mark".equals(change.op.path("operation").asText()))
                reject(400, "Permanently marked HP can only be marked.", actorId);
        } else if (track && target.equals("companionStress")) {
            // The companion's Stress (the sheet's companion.stress), while a source declares a companion and it exists.
            JsonNode stress = sheet.path("companion").path("stress");
            if (CompanionDeclarations.rules(sheet) == null || !stress.isObject())
                reject(400, "This character has no companion.", actorId);
            change.current = finiteNumber(stress.path("on"), "companion Stress value", actorId);
            change.maximum = finiteNumber(stress.path("slots"), "companion Stress maximum", actorId);
        } else if (track && target.equals("gold")) {
            // Gold: the character's coins, an amount without a maximum (absent or null is 0).
            JsonNode value = sheet.path("gold");
            change.current = value.isMissingNode() || value.isNull() ? 0 : finiteNumber(value, "gold value", actorId);
            change.maximum = Double.POSITIVE_INFINITY;
        } else if (track) {
            String field = target.equals("armor") ? "armorTrack" : target;
            JsonNode value = sheet.path(field);
            change.current = finiteNumber(value.path("on"), field + " value", actorId);
            change.maximum = finiteNumber(value.path("slots"), field + " maximum", actorId);
        } else if (change.pool) {
            // Only a pool this character's runnable v2 sources declare or bind with write access, defined by an
            // active source, can change. Its value is the saved number, else the definition's initial value (an unusable
            // saved value rejects), and its capacity is the definition's maximum within its group's groupMax room. The
            // check reads the sheet as this batch has changed it so far. Pool writes are checked from the running source
            // of the operation's own run.
            PassiveStatFold.PoolWrite write;
            try {
                write = CharacterSheetRules.poolWrite(sheet, c.fear, c.disabledActors, target, c.run.source());
            } catch (IllegalArgumentException e) {
                throw new Rejection(400, e.getMessage(), actorId);
            }
            change.current = c.sourceResources.getOrDefault(change.resourceKey, write.current());
            if (Math.abs(change.current) > 1_000_000) reject(400, "Shared pool values must be within +/-1000000.", actorId);
            change.maximum = write.capacity() == null ? Double.POSITIVE_INFINITY : write.capacity();
        } else {
            ObjectNode sourceSheet = sheetForSource(c.sheets, change.ref.path("source").asText(), actorId);
            JsonNode saved = sourceSheet.path("automationState").path("sources").path(change.ref.path("source").asText())
                    .path("resources").path(target);
            change.current = c.sourceResources.getOrDefault(change.resourceKey,
                    saved.isNumber() ? finiteNumber(saved, "saved resource value", actorId) : change.before);
            if (Math.abs(change.current) > 1_000_000) reject(400, "Source resource values must be within +/-1000000.", actorId);
            change.maximum = Double.POSITIVE_INFINITY;
        }
    }

    /** The value after a {@code spend}: an amount resource loses it, a marked track marks it. */
    private static double spentValue(ResourceChange change) {
        double amount = change.amount, current = change.current;
        if (change.amountTrack || !change.track) {
            if (amount > current) reject(409, "There is not enough of this resource to pay the cost.", change.actorId);
            return current - amount;
        }
        if (amount > change.maximum - current) reject(409, "There is not enough unmarked " + change.target + " to pay this cost.", change.actorId);
        return current + amount;
    }

    /** The value after a {@code change} (gain, clear, mark or set). */
    private static double changedValue(ResourceChange change) {
        String actorId = change.actorId, target = change.target;
        boolean track = change.track, amountTrack = change.amountTrack;
        double amount = change.amount, current = change.current, maximum = change.maximum;
        String operation = oneOf(change.op.path("operation"), "resource operation", Set.of("gain", "clear", "mark", "set"), actorId);
        if (operation.equals("gain") && track && !amountTrack
                || operation.equals("mark") && amountTrack)
            reject(400, "That operation is not valid for this resource.", actorId);
        // As the browser runtime: marking a track (HP, Stress, Armor, scars, permanent HP) raises its marks; marking a
        // source resource subtracts from it. (Hope and gold cannot be marked, see above.)
        boolean lowers = operation.equals("clear") || operation.equals("mark") && !track;
        if (operation.equals("set")) {
            if (amount > maximum) reject(400, "The resource value exceeds its maximum.", actorId);
            return amount;
        }
        if (operation.equals("gain") && !track && maximum != Double.POSITIVE_INFINITY) {
            // As the browser runtime: a gain sets min(capacity, before + n), lowering a value above the capacity.
            return Math.min(maximum, current + amount);
        }
        // A mark that does not fit the inviting character's track is refused, not capped: the claimant has paid for all of it.
        if (change.foreign && !lowers && !amountTrack && amount > Math.max(0, maximum - current))
            reject(409, "The inviting character has only " + (long) Math.max(0, maximum - current) + " free " + target
                    + " to mark. Reopen the claim and try again.", actorId);
        // Clearing HP stops at the healing floor (permanently marked HP and locked HP), as the browser runtime does.
        double floor = track && target.equals("hp") && operation.equals("clear") ? Math.min(current, DeathMoves.hpHealingFloor(change.sheet)) : 0;
        return lowers ? current - Math.min(amount, current - floor)
                : current + Math.min(amount, Math.max(0, maximum - current));
    }

    /** Writes a track's new value, with the death-state follow-up of HP, scars and permanent HP. */
    private static void writeTrack(ResourceChange change, BatchOpContext c) {
        String actorId = change.actorId, target = change.target;
        ObjectNode sheet = change.sheet;
        JsonNode op = change.op;
        double next = change.next, current = change.current;
        if (!isWhole(change.before) || !isWhole(next) || next < 0 || next > change.maximum)
            reject(400, "Track values must be whole numbers within the track bounds.", actorId);
        if (target.equals("hp") && next < DeathMoves.hpHealingFloor(sheet))
            reject(400, "This action cannot clear HP below the character's locked HP.", actorId);
        if (!change.foreign) checkAfter(op.path("after"), next, "resource", actorId);
        else if (change.amountTrack && (int) (next - current) != (int) op.path("amount").asDouble())
            c.inviterGains.add(new InviterGain(target, change.spend() ? "spend" : op.path("operation").asText(), (int) op.path("amount").asDouble(), (int) (next - current), -1));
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
        c.changed.add(change.targetActor);
    }

    /** Writes a shared pool's new value into the sheet's resources map. */
    private static void writePool(ResourceChange change, BatchOpContext c) {
        String actorId = change.actorId;
        double next = change.next;
        checkAfter(change.op.path("after"), next, "resource", actorId);
        // Pool values are whole numbers from 0 to the pool's capacity, as the runtime stages them.
        if (!isWhole(change.before) || !isWhole(change.amount) || !isWhole(next) || next < 0 || next > change.maximum && next > change.current)
            reject(400, "Shared pool values must be whole numbers within the pool's maximum and group room.", actorId);
        c.sourceResources.put(change.resourceKey, next);
        ObjectNode sheet = change.sheet;
        ObjectNode resources = sheet.path("resources") instanceof ObjectNode existing ? existing : sheet.putObject("resources");
        if (!resources.has(change.target) && resources.size() >= 5000) reject(400, "The character holds too many resources.", actorId);
        resources.put(change.target, next);
        c.changed.add(change.targetActor);
    }

    /** Writes a source resource's new value into its source's saved automation state. */
    private static void writeSourceResource(ResourceChange change, BatchOpContext c) {
        String actorId = change.actorId;
        checkAfter(change.op.path("after"), change.next, "resource", actorId);
        c.sourceResources.put(change.resourceKey, change.next);
        String source = change.ref.path("source").asText();
        ObjectNode sourceSheet = sheetForSource(c.sheets, source, actorId);
        ObjectNode record = sourceRecord(sourceSheet, source, c.sourceMetadata, actorId);
        ObjectNode resources = map(record, "resources", actorId);
        putBounded(resources, change.target, MAPPER.getNodeFactory().numberNode(change.next), actorId, "resource");
        c.changed.add(ownerActor(c.sheets, sourceSheet));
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
        int gainsBefore = c.inviterGains.size();
        validateResourceOp(op, type, c);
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
        // A weapon row is one unit without a saved quantity; consuming it removes the weapon.
        boolean weapon = isWeaponRow(sheet, row);
        int actual = weapon ? 1 : boundedInt(row.path("qty"), "saved item quantity", 0, 1000000, c.actorId);
        if (actual != before) reject(409, "The item quantity changed. Reopen the action and try again.", c.actorId);
        if (after != before - amount) reject(400, "Item consumption result is invalid.", c.actorId);
        if (!weapon) row.put("qty", after);
        if (after == 0) c.emptied.add(new Object[] {sheet, row});
        sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong(0) + 1);
        c.changed.add(ownerActor(c.sheets, sheet));
        c.stockChanged.add(ownerActor(c.sheets, sheet));
    }

    private static boolean isWeaponRow(ObjectNode sheet, JsonNode row) {
        for (String field : List.of("activeWeapons", "carriedWeapons"))
            for (JsonNode weapon : sheet.path(field)) if (weapon == row) return true;
        return false;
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
