package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.ValueType.*;

/** Checks of the steps that roll or change dice (validate/steps/dice.ts). */
final class DiceSteps {
    private DiceSteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("roll", DiceSteps::roll, "damageDice", DiceSteps::damageDice, "chatRoll", DiceSteps::chatRoll,
                "damageRoll", DiceSteps::damageRoll, "table", DiceSteps::table, "editDice", DiceSteps::editDice,
                "repostRoll", DiceSteps::repostRoll, "rerollRestDie", StepChecks.NO_CHECKS);
    }

    private static ValueType roll(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.dice(step.get("dice"), at + "/dice", context);
        return ROLL;
    }

    private static ValueType chatRoll(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.dice(step.get("dice"), at + "/dice", context);
        return NUMBER;
    }

    private static ValueType table(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.dice(step.get("dice"), at + "/dice", context);
        List<double[]> ranges = new ArrayList<>();
        List<JsonNode> outcomes = list(step, "outcomes");
        for (int j = 0; j < outcomes.size(); j++) {
            JsonNode outcome = outcomes.get(j);
            double min = outcome.get("min").doubleValue();
            double max = present(outcome, "max") && !outcome.get("max").isNull() ? outcome.get("max").doubleValue() : min;
            if (max < min) throw reject(at + "/outcomes/" + j + "/max", "bounds", "Outcome maximum must be at least its minimum");
            for (double[] range : ranges)
                if (min <= range[1] && max >= range[0])
                    throw reject(at + "/outcomes/" + j + "/min", "bounds", "Table outcome ranges must not overlap");
            ranges.add(new double[]{min, max});
            v.steps(list(outcome, "steps"), at + "/outcomes/" + j + "/steps", context.fork(), false);
        }
        return NUMBER;
    }

    private static ValueType damageRoll(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.dice(step.get("dice"), at + "/dice", context);
        return ROLL;
    }

    private static ValueType damageDice(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        // each counts every hit, so it needs the success face that makes a die a hit.
        if (present(step, "each") && !present(step, "success"))
            throw reject(at + "/each", "value", "each requires success");
        v.dice(step.get("dice"), at + "/dice", context);
        return ROLL;
    }

    private static ValueType editDice(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("roll"), at + "/roll", context, ROLL);
        Context withDie = context.with("die", Expressions.rollDie());
        v.value(step.get("where"), at + "/where", withDie, BOOLEAN);
        if ("set".equals(text(step, "operation"))) {
            if (!present(step, "value")) throw reject(at + "/value", "value", "Setting a die requires a value");
            v.value(step.get("value"), at + "/value", withDie, NUMBER);
        } else if (present(step, "value")) throw reject(at + "/value", "value", "Only set accepts an explicit die value");
        return ROLL;
    }

    private static ValueType repostRoll(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        // The dice of the posted roll the player may remove; the rule's own steps only (see templateContext).
        v.value(step.get("where"), at + "/where", context.with("die", Expressions.rollDie()), BOOLEAN);
        if (present(step, "consequence") && step.get("consequence").textValue().replace("{result}", "").matches("(?s).*[{}].*"))
            throw reject(at + "/consequence", "value", "A consequence can only contain the {result} placeholder");
        return NUMBER;
    }
}
