package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.StepPlace;

import java.util.Map;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.ValueType.ENTITY;
import static dmmt.online.automation.ValueType.NUMBER;

/**
 * Checks of a source's entity steps: createEntity, updateEntity, removeEntity and summonEntities
 * (validate/steps/entities.ts).
 */
final class EntitySteps {
    private EntitySteps() { }

    static Map<String, StepCheck> checks() {
        return Map.of("createEntity", EntitySteps::createEntity, "updateEntity", EntitySteps::updateEntity,
                "removeEntity", EntitySteps::removeEntity, "summonEntities", EntitySteps::summonEntities);
    }

    private static ValueType summonEntities(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("count"), at + "/count", context, NUMBER);
        return null;
    }

    private static ValueType createEntity(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        for (String key : Js.keys(step.get("stats")))
            v.value(step.get("stats").get(key), Js.pointer(at + "/stats", key), context, NUMBER);
        return ENTITY;
    }

    private static ValueType updateEntity(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("entity"), at + "/entity", context, ENTITY);
        for (String key : Js.keys(step.get("stats"))) {
            if (context.stats() != null && !context.stats().contains(key))
                throw reject(Js.pointer(at + "/stats", key), "reference", "No createEntity step of this source declares the stat \"" + key + "\"");
            v.value(step.get("stats").get(key), Js.pointer(at + "/stats", key), context, NUMBER);
        }
        return null;
    }

    private static ValueType removeEntity(Checker v, JsonNode step, String at, Context context, StepPlace place) {
        v.value(step.get("entity"), at + "/entity", context, ENTITY);
        return null;
    }
}
