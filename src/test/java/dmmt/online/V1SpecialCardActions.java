package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/**
 * Frozen v1 reference (task M5): v1's host special card actions (Vitality, Mass Disguise, Night Terror) and v1's Vitality effect
 * record, moved out of {@code SpecialCardActions} when the host stopped writing v1 effects. Parity tests compare the v2 runtime's
 * results with what this v1 code produced; nothing in the application calls it.
 */
final class V1SpecialCardActions {
    record Result(int fear, List<Campaign.Countdown> countdowns, List<String> lines, DiceRoller.Result roll) {}

    static Result apply(ObjectNode sheet, Campaign.Actor actor, Campaign campaign, String kind, JsonNode request,
                        int maxDice, java.util.Random random) {
        var countdowns = new ArrayList<>(campaign.getCountdowns());
        var lines = new ArrayList<String>();
        int fear = campaign.getFear();
        DiceRoller.Result roll = null;
        switch (kind) {
            case "vitality" -> {
                if (sheet.path("vitalityBenefits").size() > 0) throw new IllegalArgumentException("Vitality has already been used permanently.");
                JsonNode choices = request.path("choices");
                var distinct = new HashSet<String>();
                if (!choices.isArray() || choices.size() != 2) throw new IllegalArgumentException("Choose two distinct Vitality benefits.");
                for (JsonNode choice : choices)
                    if (!choice.isTextual() || !List.of("hp", "stress", "thresholds").contains(choice.asText()) || !distinct.add(choice.asText()))
                        throw new IllegalArgumentException("Choose two distinct Vitality benefits.");
                var totalChanges = new java.util.HashMap<String, Integer>();
                for (String trackName : List.of("hp", "stress")) if (distinct.contains(trackName)) {
                    if (!(sheet.path(trackName) instanceof ObjectNode track)) throw new IllegalArgumentException("Missing character resource track.");
                    int slots = track.path("slots").asInt() + 1;
                    totalChanges.put(trackName, Math.max(slots, track.path("total").asInt()) - track.path("total").asInt());
                    track.put("slots", slots);
                    track.put("total", Math.max(slots, track.path("total").asInt()));
                    lines.add("Permanently gained one " + ("hp".equals(trackName) ? "Hit Point" : "Stress") + " slot.");
                }
                if (distinct.contains("thresholds")) lines.add("Permanently gained +2 to both damage thresholds.");
                sheet.set("vitalityBenefits", choices.deepCopy());
                migrateVitality(sheet);
                ObjectNode totals = ((ObjectNode) vitalityEffect(sheet)).putObject("vitalityTotalChanges");
                totalChanges.forEach((stat, change) -> { if (change != 0) totals.put(stat, change); });
                if (!actor.isTestingCharacter()) {
                    var loadout = sheet.withArray("loadout");
                    boolean moved = false;
                    for (int i = 0; i < loadout.size(); i++) if ("Vitality".equals(loadout.get(i).path("name").asText())) {
                        sheet.withArray("vault").add(loadout.remove(i));
                        moved = true;
                        break;
                    }
                    if (!moved) throw new IllegalArgumentException("Vitality must be in the active loadout.");
                    lines.add("Vitality is permanently vaulted.");
                } else lines.add("Testing: Vitality remains in the fixed loadout, permanently used and unavailable.");
            }
            case "massDisguise" -> {
                if (!(sheet.path("stress") instanceof ObjectNode stress) || stress.path("on").asInt() >= stress.path("slots").asInt())
                    throw new IllegalArgumentException("Not enough unmarked Stress.");
                stress.put("on", stress.path("on").asInt() + 1);
                String name = ("Mass Disguise — " + actor.getName()).replaceAll("[\\r\\n]", " ");
                countdowns.add(new Campaign.Countdown(UUID.randomUUID().toString(), name.substring(0, Math.min(100, name.length())), 8, 8));
                lines.add("Marked 1 Stress and activated Mass Disguise Countdown (8). The GM ticks it down as a consequence; the disguises drop when it triggers.");
            }
            case "nightTerror" -> {
                JsonNode amount = request.path("amount");
                if (!amount.isInt() || amount.asInt() < 0 || amount.asInt() > fear)
                    throw new IllegalArgumentException("Choose a whole number of stolen Fear from 0 to the live GM pool (" + fear + ").");
                int count = amount.asInt();
                fear -= count;
                if (count > 0) roll = DiceRoller.roll(count + "d6", maxDice, random);
                lines.add("Stole and discarded " + count + " GM Fear (remaining: " + fear + ").");
                lines.add("Damage to each Horrified target: " + (roll == null ? "0 (no Fear stolen)" : roll.total()) + ".");
            }
            default -> throw new IllegalArgumentException("Unknown special card action.");
        }
        return new Result(fear, countdowns, lines, roll);
    }

    /** v1's Vitality effect record (manualChanges, vitalityTotalChanges and a v1 thresholds modifier). */
    static void migrateVitality(ObjectNode sheet) {
        if (sheet.path("vitalityBenefits").isEmpty() || sheet.path("vitalityEffectRemoved").asBoolean()
                || vitalityEffect(sheet) != null) return;
        ObjectNode effect = sheet.withArray("effects").addObject();
        effect.put("id", "vitality-permanent").put("name", "Vitality").put("kind", "buff")
                .put("until", "manual").put("source", "Vitality").put("vitality", true);
        ObjectNode changes = effect.putObject("manualChanges");
        ObjectNode totals = effect.putObject("vitalityTotalChanges");
        var descriptions = new ArrayList<String>();
        for (JsonNode benefit : sheet.path("vitalityBenefits")) {
            String stat = benefit.asText();
            if ("hp".equals(stat) || "stress".equals(stat)) {
                changes.put(stat, 1);
                JsonNode track = sheet.path(stat);
                if (track.path("total").asInt() == track.path("slots").asInt()) totals.put(stat, 1);
                descriptions.add("+1 " + ("hp".equals(stat) ? "HP" : "Stress") + " slot");
            } else if ("thresholds".equals(stat)) {
                effect.withArray("modifiers").addObject().put("stat", "thresholds").put("value", 2);
                descriptions.add("+2 to both damage thresholds");
            }
        }
        effect.put("text", "Permanent benefits: " + String.join(", ", descriptions)
                + ". Removable only in sheet edit mode; removal reverses these benefits.");
    }

    private static JsonNode vitalityEffect(ObjectNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (effect.path("vitality").asBoolean()) return effect;
        return null;
    }

    private V1SpecialCardActions() {}
}
