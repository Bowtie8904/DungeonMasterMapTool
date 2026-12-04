package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

import java.util.Map;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.Contexts.BORROW_CONTEXT;
import static dmmt.online.automation.Contexts.DEATH_MOVE_ACTION_CONTEXT;
import static dmmt.online.automation.Contexts.DEATH_MOVE_CONTEXT;
import static dmmt.online.automation.Contexts.HELP_ALLY_CONTEXT;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.ValueType.*;

/**
 * Checks of the steps the core resolves for the character: transform, borrowCard, moveCard, replaceAncestry, helpAlly and
 * death moves (validate/steps/character.ts).
 */
final class CharacterSteps {
    private CharacterSteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("transform", CharacterSteps::transform, "borrowCard", CharacterSteps::borrowCard,
                "moveCard", CharacterSteps::moveCard, "replaceAncestry", CharacterSteps::replaceAncestry,
                "helpAlly", CharacterSteps::helpAlly, "deathMove", CharacterSteps::deathMove);
    }

    private static ValueType deathMove(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!place.topLevel()) throw reject(at, "context", present(step, "move") ? DEATH_MOVE_ACTION_CONTEXT : DEATH_MOVE_CONTEXT);
        return null;
    }

    private static ValueType helpAlly(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!place.topLevel() || !"action".equals(type(context.trigger()))) throw reject(at, "context", HELP_ALLY_CONTEXT);
        return null;
    }

    /** A top-level step of an action rule; the chosen card is {name, level, from}. */
    private static ValueType borrowCard(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (!place.topLevel()) throw reject(at, "context", BORROW_CONTEXT);
        return object("name", STRING, "level", NUMBER, "from", STRING);
    }

    /** A catalog form is always named; evolution raises a trait of a form the player picks. */
    private static ValueType transform(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        if (present(step, "catalog") && !present(step, "form"))
            throw reject(at + "/catalog", "value", "A catalog transformation names its form");
        if (present(step, "evolution") && present(step, "form"))
            throw reject(at + "/evolution", "value", "Evolution raises a trait of a form the player picks; remove form or evolution");
        return null;
    }

    /** A card move binds the card that went to the vault. */
    private static ValueType moveCard(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        return object("name", STRING, "level", NUMBER, "domain", STRING);
    }

    /** The ancestry (possibly a mixed "A / B") and the one feature of it the character keeps. */
    private static ValueType replaceAncestry(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("ancestry"), at + "/ancestry", context, STRING);
        v.value(step.get("feature"), at + "/feature", context, STRING);
        return null;
    }
}
