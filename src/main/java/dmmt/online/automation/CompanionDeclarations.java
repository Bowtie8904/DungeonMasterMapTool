package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Task J2 (companion lifecycle): host reads of a source's companion declarations, mirroring {@code companionDeclaration},
 * {@code companionTrainingCount}, {@code companionRules}, {@code companionAvailable} and the option capabilities in
 * companion.ts. A source declares the companion as a v2 {@code companion} step of an unconditional passive rule;
 * {@code companionTraining} likewise. A v2 option names its capabilities ({@code stat: "hope"}, {@code armored},
 * {@code rescue}). Task M3: v1 {@code automation.companion} and {@code companionTraining} are no longer read. See
 * "Companion lifecycle (J2)" in docs/AUTOMATION_V2_SCHEMA.md.
 */
public final class CompanionDeclarations {
    private CompanionDeclarations() { }

    /** The first v2 {@code companion} step of an unconditional passive rule of an automation object, or null. */
    public static JsonNode of(JsonNode automation) {
        if (automation == null || !automation.isObject() || !automation.has("rules")) return null;
        return declaration(automation, "companion");
    }

    /** The extra training picks an automation object grants: its v2 {@code companionTraining} step's count, or 0. */
    public static double trainingCount(JsonNode automation) {
        if (automation == null || !automation.isObject() || !automation.has("rules")) return 0;
        JsonNode step = declaration(automation, "companionTraining");
        return step == null ? 0 : step.path("count").asDouble();
    }

    /** The first sheet feature whose automation declares truthy companion rules ({@code companionRules}), or null. */
    public static JsonNode ownerFeature(JsonNode sheet) {
        for (JsonNode feature : sheet.path("features"))
            if (Js.truthy(of(feature.get("automation")))) return feature;
        return null;
    }

    /** The sheet's companion rules ({@code companionRules(c)}): the first feature's declaration, or null. */
    public static JsonNode rules(JsonNode sheet) {
        JsonNode owner = ownerFeature(sheet);
        return owner == null ? null : of(owner.get("automation"));
    }

    /** {@code companionAvailable}: declared, created, not unavailable and with an unmarked companion Stress slot. */
    public static boolean available(JsonNode sheet) {
        JsonNode companion = sheet.get("companion");
        if (rules(sheet) == null || !Js.truthy(companion) || Js.truthy(companion.get("unavailable"))) return false;
        JsonNode stress = companion.get("stress");
        return stress != null && Js.toNumber(stress.get("on")) < Js.toNumber(stress.get("slots"));
    }

    /** How many saved training picks have this option ID, or 0 while no source declares a companion ({@code companionTraining}). */
    public static double training(JsonNode sheet, String id) {
        JsonNode companion = sheet.get("companion");
        if (rules(sheet) == null || !Js.truthy(companion)) return 0;
        int count = 0;
        for (JsonNode training : companion.path("training"))
            if (training.path("id").isTextual() && training.get("id").textValue().equals(id)) count++;
        return count;
    }

    /**
     * Whether the companion was trained in an option with the capability {@code armored} or {@code rescue}: a trained option of
     * the declared v2 rules must name it (task M3: v1's training IDs no longer decide); false without rules.
     */
    public static boolean trainedCapability(JsonNode sheet, String capability) {
        JsonNode rules = rules(sheet);
        JsonNode trainings = sheet.path("companion").path("training");
        if (rules == null) return false;
        for (JsonNode option : rules.path("options")) {
            if (!option.path(capability).asBoolean()) continue;
            for (JsonNode training : trainings)
                if (training.path("id").asText().equals(option.path("id").asText())) return true;
        }
        return false;
    }

    /** The first step of the type in an unconditional passive rule of a v2 automation, or null. */
    private static JsonNode declaration(JsonNode automation, String type) {
        for (JsonNode rule : automation.path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText(null)) || rule.has("condition")) continue;
            for (JsonNode step : rule.path("steps"))
                if (type.equals(step.path("type").asText(null))) return step;
        }
        return null;
    }
}
