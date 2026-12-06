package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.model.DmProject;
import dmmt.online.automation.SourceAutomation;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * The host-read token markers of a character's stored effect instances: the passive {@code tokenLight} and
 * {@code tokenAppearance} steps of each v2 effect, in sheet order. Like {@link MoveValidator}'s movement block, only an effect
 * with the marker at the top level of a rule is validated, and an invalid effect is logged and contributes nothing.
 */
final class ActorEffectMarkers {
    private static final Logger LOG = Logger.getLogger(ActorEffectMarkers.class.getName());
    static final double MIN_SIZE_MULTIPLIER = 0.25;
    static final double MAX_SIZE_MULTIPLIER = 4;

    private ActorEffectMarkers() { }

    /** The validated passive {@code type} marker steps of the sheet's effects, in sheet order. */
    static List<JsonNode> steps(JsonNode sheet, String type) {
        List<JsonNode> found = new ArrayList<>();
        if (sheet == null) return found;
        for (JsonNode effect : sheet.path("effects")) {
            SourceAutomation automation = SourceAutomation.of(effect.path("automation"));
            if (!automation.isV2()) continue;
            boolean marked = false;
            for (JsonNode rule : automation.raw().path("rules"))
                for (JsonNode step : rule.path("steps"))
                    marked |= type.equals(step.path("type").asText());
            if (!marked) continue;
            var validation = automation.validate("classes", effect.path("name").asText("effect"), SourceAutomation.paramTypes(effect));
            if (!validation.valid()) {
                LOG.warning("Ignoring the " + type + " marker of an invalid v2 effect: " + validation.problem());
                continue;
            }
            for (var step : validation.automation().steps("passive", type)) found.add(step.node());
        }
        return found;
    }

    /**
     * The factor the sheet's effects scale the character's tokens by: the product of their {@code tokenAppearance.sizeMultiplier}
     * values, kept within {@link #MIN_SIZE_MULTIPLIER} and {@link #MAX_SIZE_MULTIPLIER}; 1 without one.
     */
    static double sizeMultiplier(JsonNode sheet) {
        double multiplier = 1;
        for (JsonNode step : steps(sheet, "tokenAppearance"))
            multiplier *= step.path("sizeMultiplier").asDouble(1);
        return Math.max(MIN_SIZE_MULTIPLIER, Math.min(MAX_SIZE_MULTIPLIER, multiplier));
    }

    /** Applies the sheet's size multiplier to the token; whether it changed. A missing sheet resets it. */
    static boolean synchronizeSize(DmProject.TokenInstance token, JsonNode sheet) {
        double multiplier = sizeMultiplier(sheet);
        Double stored = multiplier == 1 ? null : multiplier;
        if (Objects.equals(token.getSizeMultiplier(), stored)) return false;
        token.setSizeMultiplier(stored);
        return true;
    }
}
