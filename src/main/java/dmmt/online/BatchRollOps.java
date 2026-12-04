package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchChecks.*;
import static dmmt.online.BatchPostedRollOps.*;

/**
 * Batch operations of new rolls and reports.
 */
final class BatchRollOps {
    private BatchRollOps() { }

    /**
     * A report operation's structured form ({@code template}, its {@code values} and {@code changes}: placeholder -> how many
     * operations back the {@code change} it states is), checked to fill to the operation's text. When a stated change is a gain of the
     * inviting character the live sheet applied differently, the line restated with the applied amount.
     */
    private static Optional<LineCorrection> reportCorrection(JsonNode op, int index, JsonNode operations, String reported,
                                                             List<InviterGain> inviterGains, String actorId) {
        if (!op.has("template") && !op.has("values") && !op.has("changes")) return Optional.empty();
        String template = text(op.path("template"), "report template", 0, 1000);
        ObjectNode values = object(op.path("values"), "report values");
        ObjectNode changes = object(op.path("changes"), "report changes");
        if (values.size() > 100 || changes.isEmpty() || changes.size() > 100) reject(400, "Invalid report values.", actorId);
        Map<String, Object> filled = new LinkedHashMap<>();
        values.properties().forEach(entry -> filled.put(entry.getKey(), text(entry.getValue(), "report value", 0, 1000)));
        if (!TextTemplates.format(template, filled).equals(reported)) reject(400, "The report text does not match its template.", actorId);
        Map<String, Object> applied = new LinkedHashMap<>(filled);
        boolean differs = false;
        for (var entry : changes.properties()) {
            if (!filled.containsKey(entry.getKey())) reject(400, "A report change names no value of its text.", actorId);
            int back = boundedInt(entry.getValue(), "report change", 1, index, actorId);
            if (!"change".equals(operations.path(index - back).path("type").asText()))
                reject(400, "A report change must name a change operation.", actorId);
            for (InviterGain gain : inviterGains)
                if (gain.index() == index - back && "gain".equals(gain.operation())) {
                    applied.put(entry.getKey(), String.valueOf(gain.applied()));
                    differs = true;
                }
        }
        return differs ? Optional.of(new LineCorrection(reported, TextTemplates.format(template, applied))) : Optional.empty();
    }

    private static void validateRollOperation(JsonNode op, String type, String actorId) {
        switch (type) {
            case "roll" -> {
                closed(op, Set.of("type", "label", "roll"), Set.of("type", "roll"));
                if (op.has("label")) text(op.path("label"), "roll label", 0, 240);
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
            }
            case "chatRoll" -> {
                closed(op, Set.of("type", "label", "roll"), Set.of("type", "label", "roll"));
                text(op.path("label"), "roll label", 1, 240);
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
            }
            case "damageRoll" -> {
                closed(op, Set.of("type", "damageType", "roll"), Set.of("type", "roll"));
                if (op.has("damageType")) oneOf(op.path("damageType"), "damage type", Set.of("physical", "magic"), actorId);
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
            }
            case "table" -> {
                closed(op, Set.of("type", "roll", "outcome", "text"), Set.of("type", "roll", "outcome", "text"));
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
                boundedInt(op.path("outcome"), "table outcome", 0, 1000, actorId);
                text(op.path("text"), "table text", 0, 1000);
            }
            case "editDice" -> {
                closed(op, Set.of("type", "operation", "from", "roll"),
                        Set.of("type", "operation", "from", "roll"));
                oneOf(op.path("operation"), "dice edit", Set.of("reroll", "double", "remove", "set"), actorId);
                text(op.path("from"), "roll reference", 1, 128);
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
            }
            case "requestRoll" -> {
                closed(op, Set.of("type", "roll"), Set.of("type", "roll"));
                rollData(op.path("roll").path("roll"), actorId);
            }
            default -> throw new IllegalStateException(type);
        }
    }

    private static void rollData(JsonNode roll, String actorId) {
        if (!roll.isObject()) reject(400, "Roll data must be an object.", actorId);
        closed(roll, Set.of("kind", "tags", "weapon", "magic", "weaponName", "weaponRange", "ownWeapon",
                        "damageSource", "spellCard", "spellDomain", "total", "hasDuality", "hope", "fear",
                        "critical", "outcome", "successKnown", "success", "difficulty", "dice", "faces", "attackOutcome"),
                Set.of("kind", "tags", "weapon", "magic", "weaponName", "weaponRange", "ownWeapon",
                        "damageSource", "spellCard", "spellDomain", "total", "hasDuality", "hope", "fear",
                        "critical", "outcome", "successKnown", "success", "difficulty", "dice"));
        text(roll.path("kind"), "roll kind", 0, 240);
        if (!roll.path("tags").isArray() || roll.path("tags").size() > 1000)
            reject(400, "Roll tags must contain at most 1000 entries.", actorId);
        for (JsonNode tag : roll.path("tags")) text(tag, "roll tag", 0, 240);
        for (String field : List.of("weapon", "magic", "ownWeapon", "hasDuality", "critical", "successKnown", "success"))
            if (!roll.path(field).isBoolean()) reject(400, "Roll field " + field + " must be boolean.", actorId);
        for (String field : List.of("weaponName", "weaponRange", "damageSource", "spellCard", "spellDomain", "outcome"))
            text(roll.path(field), "roll " + field, 0, 240);
        if (roll.has("attackOutcome")) {
            text(roll.path("attackOutcome"), "roll attackOutcome", 0, 240);
            if (!List.of("", "hope", "fear", "critical").contains(roll.path("attackOutcome").asText()))
                reject(400, "Roll attackOutcome must be hope, fear, critical or empty.", actorId);
            if (!roll.path("attackOutcome").asText().isEmpty() && !"damage".equals(roll.path("kind").asText()))
                reject(400, "Roll attackOutcome requires a damage roll.", actorId);
        }
        double total = finiteNumber(roll.path("total"), "roll total", actorId);
        if (Math.abs(total) > 1_000_000) reject(400, "Roll totals must be within +/-1000000.", actorId);
        for (String field : List.of("hope", "fear", "difficulty"))
            if (Math.abs(finiteNumber(roll.path(field), field, actorId)) > 1_000_000)
                reject(400, "Roll values must be within +/-1000000.", actorId);
        if (!roll.path("dice").isArray() || roll.path("dice").size() > 1000)
            reject(400, "Rolls may contain at most 1000 dice.", actorId);
        if (roll.has("faces")) {
            if (!roll.path("faces").isArray() || roll.path("faces").size() > 1000)
                reject(400, "Rolls may contain at most 1000 faces.", actorId);
            for (JsonNode face : roll.path("faces"))
                if (Math.abs(finiteNumber(face, "roll face", actorId)) > 1_000_000) reject(400, "Die faces must be within +/-1000000.", actorId);
        }
        for (JsonNode die : roll.path("dice")) {
            // option: the option: roll tag of the roll option whose contribution rolled the die.
            // resource: the pool whose dice the die's contribution rolled.
            closed(die, Set.of("face", "sides", "kept", "source", "pool", "option", "resource"),
                    Set.of("face", "sides", "kept", "source", "pool"));
            if (die.has("option")) text(die.path("option"), "die option", 0, 600);
            if (die.has("resource")) text(die.path("resource"), "die resource", 0, 128);
            double face = finiteNumber(die.path("face"), "die face", actorId);
            if (Math.abs(face) > 1_000_000) reject(400, "Die faces must be within +/-1000000.", actorId);
            boundedInt(die.path("sides"), "die sides", 1, 1000000, actorId);
            if (!die.path("kept").isBoolean()) reject(400, "Die kept must be boolean.", actorId);
            text(die.path("source"), "die source", 0, 1024);
            text(die.path("pool"), "die pool", 0, 240);
        }
        if (!roll.path("hasDuality").asBoolean()
                && (roll.path("hope").asInt() != 0 || roll.path("fear").asInt() != 0
                    || roll.path("critical").asBoolean() || !roll.path("outcome").asText().isEmpty()))
            reject(400, "Non-Duality rolls cannot include Hope/Fear or an outcome.", actorId);
        if (!roll.path("successKnown").asBoolean()
                && (roll.path("success").asBoolean() || roll.path("difficulty").asInt() != 0))
            reject(400, "An unknown success result cannot include success or difficulty.", actorId);
        if (!roll.path("weapon").asBoolean()
                && (!roll.path("weaponName").asText().isEmpty() || !roll.path("weaponRange").asText().isEmpty()
                    || roll.path("ownWeapon").asBoolean()))
            reject(400, "A roll without a weapon cannot include weapon details.", actorId);
        if (roll.path("spellCard").asText().isEmpty() != roll.path("spellDomain").asText().isEmpty())
            reject(400, "Spell card and domain must be supplied together.", actorId);
    }

    private static String summarizeRoll(JsonNode op) {
        JsonNode roll = op.path("roll").path("roll");
        String label = op.path("label").asText("");
        return label.isBlank() ? "" : TextCatalog.sharedText("report.chatRoll", Map.of("label", label, "result", roll.path("total").asText()));
    }

    static void report(JsonNode op, String type, BatchOpContext c) {
        closed(op, Set.of("type", "source", "text", "template", "values", "changes"), Set.of("type", "source", "text"));
        sourceKey(op, c.sourceMetadata, c.actorId);
        String reported = text(op.path("text"), "report text", 0, 1000);
        c.reports.add(reported);
        reportCorrection(op, c.index, c.operations, reported, c.inviterGains, c.actorId).ifPresent(c.lineCorrections::add);
    }

    static void editDice(JsonNode op, String type, BatchOpContext c) {
        if (op.has("source") || "event-roll".equals(op.path("from").asText())) {
            int from = c.runPosted.size();
            postedRoll(op, type, c.posted, c.request, c.run.source(), c.run.rule(), c.run.label(), c.sourceMetadata, c.stepUses, c.runPosted, c.actorId);
            c.reports.addAll(c.runPosted.subList(from, c.runPosted.size()));
        }
        else {
            validateRollOperation(op, type, c.actorId);
            String rollText = summarizeRoll(op);
            if (!rollText.isEmpty()) c.reports.add(rollText);
        }
    }

    static void roll(JsonNode op, String type, BatchOpContext c) {
        validateRollOperation(op, type, c.actorId);
        String rollText = summarizeRoll(op);
        if (!rollText.isEmpty()) c.reports.add(rollText);
    }
}
