package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Binding;
import dmmt.online.automation.Scope.Declarations;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.Contexts.*;
import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;
import static dmmt.online.automation.StepTree.walk;
import static dmmt.online.automation.ValueType.NUMBER;

/**
 * A source's declarations (resources, pool bindings, counters, state, entity kinds and mode groups), read from its rules before
 * any rule is checked, with the checks of the declarations and host-read markers that must stand directly in a rule, and of
 * the presentation fields that name declarations. Mirrors web/src/automation/validate/declarations.ts.
 */
final class SourceDeclarations {
    private SourceDeclarations() { }

    /** What a source may declare once, collected over its rules. */
    private static final class SourceOnce {
        boolean generatedWeapon;
        /** At most one companion and one companionTraining declaration (and so on) per source. */
        final Set<String> companionSteps = new HashSet<>();
        /** Entity pools by resource (resource, path), checked against the declarations once every rule was read. */
        final List<String[]> entityPools = new ArrayList<>();
        /** The forms this source declares, as "<group>/<name>". */
        final Set<String> forms = new HashSet<>();
        boolean deathMove;
    }

    /** The declarations of an automation block; {@code singleRulePath} is the path of a rule definition validated on its own. */
    static Declarations declare(Checker v, JsonNode automation, String path, String singleRulePath) {
        Declarations declared = new Declarations();
        Set<String> ids = new HashSet<>();
        List<JsonNode> rules = list(automation, "rules");
        SourceOnce once = new SourceOnce();
        for (int i = 0; i < rules.size(); i++) {
            JsonNode rule = rules.get(i);
            String rulePath = singleRulePath != null ? singleRulePath : path + "/rules/" + i;
            // A generated weapon is source configuration the sheet reads without running the rule.
            List<JsonNode> steps = list(rule, "steps");
            for (int j = 0; j < steps.size(); j++) {
                if (!"generatedWeapon".equals(type(steps.get(j)))) continue;
                String at = rulePath + "/steps/" + j;
                if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                    throw reject(at, "context", "A generated weapon requires an unconditional passive rule");
                if (once.generatedWeapon) throw reject(at, "duplicate", "A source grants at most one generated weapon");
                once.generatedWeapon = true;
            }
            String id = text(rule, "id");
            if (ids.contains(id)) throw reject(path + "/rules/" + i + "/id", "duplicate", "Duplicate rule \"" + id + "\"");
            // State field edits run as a one-step rule with this ID (surfaces.ts stateFieldEdit).
            if (id.equals("state-field"))
                throw reject(path + "/rules/" + i + "/id", "reserved", "The rule ID \"state-field\" is reserved for state field edits");
            ids.add(id);
            for (int j = 0; j < steps.size(); j++) {
                JsonNode step = steps.get(j);
                String at = rulePath + "/steps/" + j;
                markerChecks(v, rules, rule, step, at, once);
                if (DECLARATIONS.contains(type(step))) declare(declared, rule, step, at);
            }
            walk(steps, step -> {
                if ("createEntity".equals(type(step))) {
                    Set<String> stats = declared.entities.computeIfAbsent(text(step, "kind"), k -> new LinkedHashSet<>());
                    step.get("stats").fieldNames().forEachRemaining(stats::add);
                } else if ("setMode".equals(type(step))) {
                    declared.modes.add(text(step, "group"));
                }
            });
        }
        // An entity pool counts entities in a resource the source can change (its own, or a write binding).
        for (String[] pool : once.entityPools) {
            if (!declared.resources.contains(pool[0])) throw reject(pool[1], "reference", "Undeclared resource \"" + pool[0] + "\"");
            Binding binding = declared.bindings.get(pool[0]);
            if (binding != null && "read".equals(binding.access()))
                throw reject(pool[1], "reference", "The pool binding \"" + pool[0] + "\" is read-only; entities need a resource the source can change");
        }
        return declared;
    }

    /** The counter a step names, declared anywhere in the automation's rules. */
    private static JsonNode declaredCounter(List<JsonNode> rules, String id) {
        for (JsonNode rule : rules)
            for (JsonNode candidate : list(rule, "steps"))
                if ("counter".equals(type(candidate)) && id.equals(text(candidate, "id"))) return candidate;
        return null;
    }

    /** The checks of the host-read markers and source-level declarations of a rule's top-level step. */
    private static void markerChecks(Checker v, List<JsonNode> rules, JsonNode rule, JsonNode step, String at, SourceOnce once) {
        String kind = type(step);
        if (HOST_MARKERS.contains(kind) && present(rule, "condition"))
            throw reject(at, "context", "Token markers require an unconditional passive rule");
        if ("counterMax".equals(kind) && present(rule, "condition")) throw reject(at, "context", COUNTER_MAX_CONTEXT);
        if ("companion".equals(kind) || "companionTraining".equals(kind) || "unarmoredBase".equals(kind)
                || "creation".equals(kind) || "ignoreWeaponBurden".equals(kind)) {
            if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                throw reject(at, "context", "unarmoredBase".equals(kind) ? UNARMORED_CONTEXT
                        : "creation".equals(kind) || "ignoreWeaponBurden".equals(kind) ? CREATION_CONTEXT : COMPANION_CONTEXT);
            if (!once.companionSteps.add(kind)) throw reject(at, "duplicate", "A source declares at most one " + kind + " step");
        }
        if (("helpExperiences".equals(kind) || "helpEvasion".equals(kind)) && present(rule, "condition"))
            throw reject(at, "context", HELP_MARKER_CONTEXT);
        if (("tagTeamBonus".equals(kind) || "tagTeamWay".equals(kind)) && present(rule, "condition"))
            throw reject(at, "context", TAG_TEAM_CONTEXT);
        if ("helpAlly".equals(kind) && (!"action".equals(type(rule.get("trigger")))
                || list(rule, "steps").stream().filter(item -> "helpAlly".equals(type(item))).count() > 1))
            throw reject(at, "context", HELP_ALLY_CONTEXT);
        if ("helpEvasion".equals(kind) || "tagTeamWay".equals(kind)) {
            // The host spends a use of this counter when it gives the Evasion or starts the Tag Team Roll, so its maximum must be a
            // number it can read.
            String counterId = text(step, "counter");
            JsonNode counter = declaredCounter(rules, counterId);
            if (counter == null) throw reject(at + "/counter", "reference", "Undeclared counter \"" + counterId + "\"");
            if (!counter.path("max").isNumber()) throw reject(at + "/counter", "value", "The counter of " + kind + " needs a literal maximum");
        }
        if ("deathMove".equals(kind)) deathMoveChecks(v, rules, rule, step, at, once);
        if ("entityPool".equals(kind)) {
            if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                throw reject(at, "context", ENTITY_POOL_CONTEXT);
            String resource = text(step, "resource");
            if (once.entityPools.stream().anyMatch(pool -> pool[0].equals(resource)))
                throw reject(at + "/resource", "duplicate", "Resource \"" + resource + "\" already counts entities of this source");
            once.entityPools.add(new String[]{resource, at + "/resource"});
        }
        if ("form".equals(kind) || "formWaiver".equals(kind)) {
            if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                throw reject(at, "context", FORM_CONTEXT);
            // A form is found by its name within its family, so a source declares each name once.
            if ("form".equals(kind) && !once.forms.add(text(step, "group") + "/" + text(step, "name")))
                throw reject(at + "/name", "duplicate", "Form \"" + text(step, "name") + "\" of \"" + text(step, "group")
                        + "\" is already declared by this source");
        }
    }

    /** A death-move action opens the core dialog; a declaration is read by the code-owned death resolution. */
    private static void deathMoveChecks(Checker v, List<JsonNode> rules, JsonNode rule, JsonNode step, String at, SourceOnce once) {
        JsonNode trigger = rule.get("trigger");
        if (present(step, "move")) {
            if (present(step, "kind") || present(step, "moves") || present(step, "bonus") || present(step, "counter")
                    || present(step, "texts"))
                throw reject(at, "value", DEATH_MOVE_FIELDS);
            if (!"action".equals(type(trigger)) || !"action".equals(trigger.path("timing").asText("action")))
                throw reject(at, "context", DEATH_MOVE_ACTION_CONTEXT);
            return;
        }
        if (!present(step, "kind")) throw reject(at, "value", DEATH_MOVE_SHAPE);
        if (!"passive".equals(type(trigger)) || present(rule, "condition")) throw reject(at, "context", DEATH_MOVE_CONTEXT);
        String deathKind = text(step, "kind");
        if ("lifeWard".equals(deathKind) != (v.effectDepth() > 0)) throw reject(at, "context", LIFE_WARD_CONTEXT);
        if (once.deathMove) throw reject(at, "duplicate", "A source declares at most one death move");
        once.deathMove = true;
        if (present(step, "counter")) {
            if (List.of("hopeBonus", "undying", "lifeWard").contains(deathKind))
                throw reject(at + "/counter", "value", "A " + deathKind + " death move spends no use; remove counter");
            String counterId = text(step, "counter");
            JsonNode counter = declaredCounter(rules, counterId);
            if (counter == null) throw reject(at + "/counter", "reference", "Undeclared counter \"" + counterId + "\"");
            if (!counter.path("max").isNumber()) throw reject(at + "/counter", "value", "The counter of a death move needs a literal maximum");
        }
    }

    /** A resource, pool binding, counter or state declaration. */
    private static void declare(Declarations declared, JsonNode rule, JsonNode step, String at) {
        String kind = type(step);
        if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
            throw reject(at, "declaration", "Resources, counters and state require an unconditional passive rule");
        String declarationId = text(step, "id");
        boolean local = kind.equals("resource") || kind.equals("bindPool");
        boolean duplicate = switch (kind) {
            case "resource", "bindPool" -> declared.resources.contains(declarationId);
            case "counter" -> declared.counters.contains(declarationId);
            default -> declared.states.containsKey(declarationId);
        };
        if (duplicate) throw reject(at + "/id", "duplicate", "Duplicate " + (local ? "resource" : kind) + " \"" + declarationId + "\"");
        String pool = text(step, "pool");
        boolean bound = pool != null && declared.bindings.values().stream().anyMatch(binding -> binding.pool().equals(pool));
        if (kind.equals("resource") && pool != null) {
            if (declared.pools.contains(pool)) throw reject(at + "/pool", "duplicate", "Duplicate pool \"" + pool + "\"");
            if (bound) throw reject(at + "/pool", "reference", "This source shares pool \"" + pool + "\"; it cannot also bind it");
            declared.pools.add(pool);
        }
        if (kind.equals("bindPool")) {
            if (declared.pools.contains(pool))
                throw reject(at + "/pool", "reference", "This source shares pool \"" + pool + "\"; it cannot also bind it");
            if (bound) throw reject(at + "/pool", "duplicate", "Pool \"" + pool + "\" is already bound");
            declared.bindings.put(declarationId, new Binding(pool, text(step, "access")));
        }
        switch (kind) {
            case "resource", "bindPool" -> declared.resources.add(declarationId);
            case "counter" -> declared.counters.add(declarationId);
            // An optional state reads as an optional value.
            default -> declared.states.put(declarationId, Js.truthy(step.get("optional"))
                    ? new ValueType.OptionalType(ValueType.parse(step.get("valueType"))) : ValueType.parse(step.get("valueType")));
        }
    }

    /** The presentation fields that name a declaration: the Spellcast counter, the editable state fields and the sheet button menus. */
    static void presentationChecks(JsonNode automation, String path, Declarations declared, String singleRulePath) {
        // The counter the card's Spellcast roll spends is declared by the source.
        JsonNode spellcastCounter = automation.path("presentation").get("spellcastCounter");
        if (spellcastCounter != null && spellcastCounter.isTextual() && !declared.counters.contains(spellcastCounter.textValue()))
            throw reject(path + "/presentation/spellcastCounter", "reference", "Undeclared counter \"" + spellcastCounter.textValue() + "\"");
        // An editable state field names a declared number or enum state (optional or not), once.
        Set<String> fields = new HashSet<>();
        JsonNode stateFields = automation.path("presentation").path("stateFields");
        for (int i = 0; i < stateFields.size(); i++) {
            String at = path + "/presentation/stateFields/" + i + "/state";
            String state = text(stateFields.get(i), "state");
            ValueType type = declared.states.get(state);
            if (type == null) throw reject(at, "reference", "Undeclared state \"" + state + "\"");
            boolean optional = type instanceof ValueType.OptionalType;
            ValueType inner = type instanceof ValueType.OptionalType o ? o.inner() : type;
            // An enum state is a choice field; `once` needs an optional state.
            if (!NUMBER.equals(inner) && !(inner instanceof ValueType.EnumType))
                throw reject(at, "state", "State field \"" + state + "\" must be a number or enum state");
            if (stateFields.get(i).has("once") && !optional)
                throw reject(path + "/presentation/stateFields/" + i + "/once", "state",
                        "State field \"" + state + "\" can only be set once when its state is optional");
            if (!fields.add(state)) throw reject(at, "duplicate", "Duplicate state field \"" + state + "\"");
        }
        // A sheet button menu has a unique id and at least one rule in it; a rule's menu is one of them.
        Set<String> menus = new HashSet<>();
        List<JsonNode> actionMenus = list(automation.path("presentation"), "actionMenus");
        for (int i = 0; i < actionMenus.size(); i++) {
            String id = text(actionMenus.get(i), "id");
            if (!menus.add(id)) throw reject(path + "/presentation/actionMenus/" + i + "/id", "duplicate", "Duplicate action menu \"" + id + "\"");
        }
        Set<String> used = new HashSet<>();
        List<JsonNode> rules = list(automation, "rules");
        for (int i = 0; i < rules.size(); i++) {
            JsonNode menu = rules.get(i).path("presentation").get("menu");
            if (menu == null || !menu.isTextual()) continue;
            String rulePath = singleRulePath != null ? singleRulePath : path + "/rules/" + i;
            if (!menus.contains(menu.textValue()))
                throw reject(rulePath + "/presentation/menu", "reference", "Undeclared action menu \"" + menu.textValue() + "\"");
            used.add(menu.textValue());
        }
        for (int i = 0; i < actionMenus.size(); i++) {
            String id = text(actionMenus.get(i), "id");
            if (!used.contains(id))
                throw reject(path + "/presentation/actionMenus/" + i, "reference", "Action menu \"" + id + "\" has no rule in it");
        }
    }
}
