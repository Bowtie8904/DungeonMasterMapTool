package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Task J2 (companion lifecycle): host reads of a source's companion declarations, mirroring {@code companionDeclaration},
 * {@code companionTrainingCount}, {@code companionRules}, {@code companionAvailable} and the option capabilities in
 * companion.ts. A source declares the companion either as v1 {@code automation.companion} or as a v2 {@code companion} step of
 * an unconditional passive rule; {@code companionTraining} likewise. The v2 step carries v1's fields, so readers of the rules
 * (options, stress, dice...) read either. A v2 option names its capabilities ({@code stat: "hope"}, {@code armored},
 * {@code rescue}); v1 rules keep v1's option IDs ({@code light-in-the-dark}, {@code armored}, {@code bonded}). See
 * "Companion lifecycle (J2)" in docs/AUTOMATION_V2_SCHEMA.md.
 */
public final class CompanionDeclarations {
    private CompanionDeclarations() { }

    /**
     * The companion rules an automation object declares: v1 {@code companion} as it is (any JSON value; callers keep v1's own
     * truthiness or object check), or the first v2 {@code companion} step of an unconditional passive rule; null when neither.
     */
    public static JsonNode of(JsonNode automation) {
        if (automation == null || !automation.isObject()) return null;
        if (automation.has("rules")) return declaration(automation, "companion");
        return automation.get("companion");
    }

    /** The extra training picks an automation object grants: v1 {@code companionTraining}, or a v2 {@code companionTraining} step. */
    public static double trainingCount(JsonNode automation) {
        if (automation == null || !automation.isObject()) return 0;
        if (automation.has("rules")) {
            JsonNode step = declaration(automation, "companionTraining");
            return step == null ? 0 : step.path("count").asDouble();
        }
        JsonNode count = automation.get("companionTraining");
        return count == null || count.isNull() ? 0 : Js.toNumber(count);
    }

    /** True for a v2 {@code companion} step rather than v1 {@code automation.companion}. */
    public static boolean isV2(JsonNode rules) {
        return rules != null && rules.isObject() && "companion".equals(rules.path("type").asText(null));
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
     * Whether the companion was trained in an option with the capability {@code armored} or {@code rescue}. With v2 rules a
     * trained option must name it; with v1 rules, or none, v1's training ID decides ({@code armored}, {@code bonded}), as v1's
     * readers checked the saved training alone.
     */
    public static boolean trainedCapability(JsonNode sheet, String capability) {
        JsonNode rules = rules(sheet);
        JsonNode trainings = sheet.path("companion").path("training");
        if (!isV2(rules)) {
            String id = capability.equals("armored") ? "armored" : "bonded";
            for (JsonNode training : trainings) if (id.equals(training.path("id").asText())) return true;
            return false;
        }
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
