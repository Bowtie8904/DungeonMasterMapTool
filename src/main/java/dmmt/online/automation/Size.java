package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;

/**
 * The size of a workflow: its expanded step count (a loop body times its iterations, a call as its template, a branch or
 * table as its largest alternative) and its depth, with the template cycle check. Mirrors
 * web/src/automation-v2/validate/size.ts.
 */
record Size(long count, int depth) {
    static final int MAX_EXPANDED_STEPS = 10000;
    static final int MAX_WORKFLOW_DEPTH = 32;
    private static final Size NONE = new Size(0, 0);

    private Size plus(Size other) {
        return new Size(count + other.count, Math.max(depth, other.depth));
    }

    static Size template(Checker v, String id, String path, List<String> stack) {
        if (stack.contains(id)) {
            List<String> cycle = new ArrayList<>(stack);
            cycle.add(id);
            throw reject(path, "cycle", "Template cycle: " + String.join(" -> ", cycle));
        }
        Size cached = v.sizes().get(id);
        if (cached != null) return cached;
        Checker.Located template = v.templates().get(id);
        if (template == null) throw reject(path, "reference", "Unknown template \"" + id + "\"");
        if (stack.size() >= MAX_WORKFLOW_DEPTH) throw reject(path, "limit", "Template depth exceeds " + MAX_WORKFLOW_DEPTH);
        List<String> next = new ArrayList<>(stack);
        next.add(id);
        Size size = measure(v, list(template.value(), "steps"), template.path() + "/steps", next);
        v.sizes().put(id, size);
        return size;
    }

    /** An effect's own automation and the automation of each feature it grants. */
    private static Size effect(Checker v, JsonNode effect, String path, List<String> stack) {
        return automation(v, effect.get("automation"), path + "/automation", stack)
                .plus(features(v, effect.get("features"), path + "/features", stack));
    }

    private static Size features(Checker v, JsonNode features, String path, List<String> stack) {
        Size size = NONE;
        if (features == null || !features.isArray()) return size;
        for (int i = 0; i < features.size(); i++)
            size = size.plus(automation(v, features.get(i).get("automation"), path + "/" + i + "/automation", stack));
        return size;
    }

    private static Size automation(Checker v, JsonNode automation, String path, List<String> stack) {
        Size size = NONE;
        List<JsonNode> rules = list(automation, "rules");
        for (int j = 0; j < rules.size(); j++)
            size = size.plus(measure(v, list(rules.get(j), "steps"), path + "/rules/" + j + "/steps", stack));
        return size;
    }

    private static Size exclusive(List<Size> alternatives) {
        long count = 0;
        int depth = 0;
        for (Size size : alternatives) {
            count = Math.max(count, size.count());
            depth = Math.max(depth, size.depth());
        }
        return new Size(count, depth);
    }

    private static String definitionKind(ValueType type) {
        ValueType inner = type instanceof ValueType.OptionalType optional ? optional.inner() : type;
        return inner instanceof ValueType.DefinitionType definition ? definition.kind() : null;
    }

    /** The definitions a registered handler step passes as arguments. */
    private static Size handler(Checker v, JsonNode step, String at, List<String> stack) {
        Size size = NONE;
        if (!v.handlers().has(text(step, "handler"))) return size;
        Map<String, ValueType> parameters = ValueType.parameters(v.handlers().get(text(step, "handler")).get("parameters"));
        for (Map.Entry<String, ValueType> parameter : parameters.entrySet()) {
            String kind = definitionKind(parameter.getValue());
            JsonNode argument = step.get("args").get(parameter.getKey());
            if (kind == null || argument == null || !v.shapes().valid(kind, argument)) continue;
            String argumentPath = Js.pointer(at + "/args", parameter.getKey());
            size = size.plus(kind.equals("effect") ? automation(v, argument.get("automation"), argumentPath, stack)
                    : measure(v, list(argument, "steps"), argumentPath + "/steps", stack));
        }
        return size;
    }

    /** What a step expands to besides itself. */
    private static Size nested(Checker v, JsonNode step, String at, List<String> stack) {
        return switch (String.valueOf(type(step))) {
            case "call" -> template(v, text(step, "template"), at + "/template", stack);
            case "branch" -> exclusive(List.of(measure(v, list(step, "then"), at + "/then", stack),
                    measure(v, list(step, "else"), at + "/else", stack)));
            case "table" -> {
                List<Size> outcomes = new ArrayList<>();
                List<JsonNode> items = list(step, "outcomes");
                for (int j = 0; j < items.size(); j++)
                    outcomes.add(measure(v, list(items.get(j), "steps"), at + "/outcomes/" + j + "/steps", stack));
                yield exclusive(outcomes);
            }
            case "forEach" -> {
                Size body = measure(v, list(step, "steps"), at + "/steps", stack);
                yield new Size(body.count() * step.get("maxIterations").longValue(), body.depth());
            }
            case "applyEffect", "setMode" -> effect(v, step.get("effect"), at + "/effect", stack);
            case "form" -> features(v, step.get("features"), at + "/features", stack);
            case "attach" -> automation(v, step.get("automation"), at + "/automation", stack);
            case "handler" -> handler(v, step, at, stack);
            default -> NONE;
        };
    }

    static Size measure(Checker v, List<JsonNode> steps, String path, List<String> stack) {
        long count = 0;
        int depth = 1;
        for (int i = 0; i < steps.size(); i++) {
            String at = Js.pointer(path, i);
            Size size = nested(v, steps.get(i), at, stack);
            count += 1 + size.count();
            depth = Math.max(depth, 1 + size.depth());
            if (count > MAX_EXPANDED_STEPS) throw reject(at, "limit", "Expanded workflow exceeds " + MAX_EXPANDED_STEPS + " steps");
            if (depth > MAX_WORKFLOW_DEPTH) throw reject(at, "limit", "Workflow depth exceeds " + MAX_WORKFLOW_DEPTH);
        }
        return new Size(count, depth);
    }
}
