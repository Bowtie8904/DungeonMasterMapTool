package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * The Vitality record and save checks of the host. Task M5: v1's special card actions (Vitality, Mass Disguise, Night Terror)
 * run in the v2 runtime (task I5); their v1 host code is the frozen test reference {@code V1SpecialCardActions}.
 */
final class SpecialCardActions {
    /**
     * Records the permanent Vitality benefits of a sheet that holds {@code vitalityBenefits} but no Vitality effect (its HP/Stress
     * slots were already granted; they are only recorded, never granted again). Task M5: the record is the v2 permanent effect
     * instance, exactly as the browser's {@code migrateVitality} (vitality.ts) builds it through {@code convertV1VitalityEffect}:
     * the +2 thresholds benefit is a passive {@code modify}, the granted slots are {@code permanentGrants} (pinned by
     * {@code vitality-migration.json}).
     */
    static void migrateVitality(ObjectNode sheet) {
        if (sheet.path("vitalityBenefits").isEmpty() || sheet.path("vitalityEffectRemoved").asBoolean()
                || vitalityEffect(sheet) != null) return;
        var benefits = new ArrayList<String>();
        for (JsonNode benefit : sheet.path("vitalityBenefits")) benefits.add(benefit.asText());
        var descriptions = new ArrayList<String>();
        for (String benefit : benefits)
            descriptions.add("thresholds".equals(benefit) ? "+2 to both damage thresholds" : "+1 " + ("hp".equals(benefit) ? "HP" : "Stress") + " slot");
        ObjectNode effect = sheet.withArray("effects").addObject();
        effect.put("key", "Vitality").put("name", "Vitality").put("kind", "buff").put("stacking", "stack")
                .put("text", "Permanent benefits: " + String.join(", ", descriptions)
                        + ". Removable only in sheet edit mode; removal reverses these benefits.");
        var rules = effect.putObject("automation").putArray("rules");
        if (benefits.contains("thresholds")) {
            ObjectNode rule = rules.addObject().put("id", "modifiers-0");
            rule.putObject("trigger").put("type", "passive");
            rule.putArray("steps").addObject().put("type", "modify").put("stat", "thresholds").put("value", 2);
        }
        effect.put("id", "vitality-permanent").put("until", "permanent").put("source", "Vitality");
        var grants = effect.putArray("permanentGrants");
        for (String stat : List.of("hp", "stress")) if (benefits.contains(stat)) {
            JsonNode track = sheet.path(stat);
            grants.addObject().put("stat", stat).put("slots", 1)
                    .put("total", track.path("total").asInt() == track.path("slots").asInt() ? 1 : 0);
        }
        effect.put("vitality", true);
    }

    private static JsonNode vitalityEffect(ObjectNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (effect.path("vitality").asBoolean()) return effect;
        return null;
    }

    static void preserveSave(ObjectNode sheet, ObjectNode previous, boolean testing) {
        preserveSave(sheet, previous, testing, false);
    }

    static void preserveSave(ObjectNode sheet, ObjectNode previous, boolean testing, boolean versionChecked) {
        migrateVitality(previous);
        JsonNode oldEffect = vitalityEffect(previous);
        JsonNode incomingEffect = vitalityEffect(sheet);
        JsonNode removal = sheet.remove("vitalityRemoval");
        if (removal != null) {
            // Edit mode is browser-local. Require explicit owner edit intent AND a current If-Match,
            // never infer authorization from a missing effect or a client-supplied tombstone.
            if (!versionChecked || oldEffect == null || !removal.path("editMode").asBoolean()
                    || !oldEffect.path("id").equals(removal.path("effectId")) || incomingEffect != null)
                throw new IllegalArgumentException("Remove Vitality in sheet edit mode on the latest sheet.");
            for (String stat : List.of("hp", "stress")) {
                int adjustment = oldEffect.path("manualChanges").path(stat).asInt();
                int totalChange = oldEffect.path("vitalityTotalChanges").path(stat).asInt();
                // Task I5: a converted Vitality effect (v2, until "permanent") records its slots as permanentGrants.
                for (JsonNode grant : oldEffect.path("permanentGrants"))
                    if (stat.equals(grant.path("stat").asText())) {
                        adjustment += grant.path("slots").asInt();
                        totalChange += grant.path("total").asInt();
                    }
                if (adjustment == 0) continue;
                int slots = Math.max(0, previous.path(stat).path("slots").asInt() - adjustment);
                int total = Math.max(slots, previous.path(stat).path("total").asInt() - totalChange);
                if (sheet.path(stat).path("slots").asInt() != slots || sheet.path(stat).path("total").asInt() != total)
                    throw new IllegalArgumentException("Vitality removal must reverse its granted slots. Refresh and retry.");
                if (sheet.path(stat) instanceof ObjectNode track)
                    track.put("on", Math.min(track.path("on").asInt(), slots));
            }
            sheet.put("vitalityEffectRemoved", true);
        } else if (previous.path("vitalityEffectRemoved").asBoolean()) {
            if (incomingEffect != null || !sheet.path("vitalityEffectRemoved").asBoolean())
                throw new IllegalArgumentException("Vitality was removed. Reload the latest sheet; its benefits cannot be restored by saving.");
            sheet.put("vitalityEffectRemoved", true);
        } else {
            sheet.remove("vitalityEffectRemoved");
            if (oldEffect != null && !oldEffect.equals(incomingEffect))
                throw new IllegalArgumentException("Vitality can only be removed in sheet edit mode; reload the latest sheet.");
            if (oldEffect == null && incomingEffect != null)
                throw new IllegalArgumentException("Use Vitality's card action to grant its benefits.");
        }
        if (previous.has("vitalityBenefits")) sheet.set("vitalityBenefits", previous.get("vitalityBenefits").deepCopy());
        else sheet.remove("vitalityBenefits");
        if (!testing && previous.path("vitalityBenefits").size() > 0) {
            var loadout = sheet.withArray("loadout");
            for (int i = loadout.size() - 1; i >= 0; i--)
                if ("Vitality".equals(loadout.get(i).path("name").asText())) {
                    loadout.remove(i);
                }
            if (previous.path("vault").isArray()) {
                var vault = sheet.withArray("vault");
                for (int i = vault.size() - 1; i >= 0; i--)
                    if ("Vitality".equals(vault.get(i).path("name").asText())) vault.remove(i);
                for (JsonNode card : previous.path("vault")) if ("Vitality".equals(card.path("name").asText())) vault.add(card.deepCopy());
            }
        }
    }

    private SpecialCardActions() {}
}
