package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.Declarations;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * What the step checks ({@link StepChecks}), the source declarations ({@link SourceDeclarations}) and the size checks
 * ({@link Size}) use of the {@link AutomationValidator}: its shared checks and the state of the validation. Mirrors
 * {@code Checker} in web/src/automation-v2/validate/checker.ts.
 */
interface Checker {
    /** A template with its JSON Pointer. */
    record Located(JsonNode value, String path) { }

    /** The category of the catalog being validated; null for a template library. */
    String category();

    /** Templates by ID: the options' libraries and the catalog's own. */
    Map<String, Located> templates();

    /** Measured template sizes by ID. */
    Map<String, Size> sizes();

    /** The registered handler signatures by name. */
    JsonNode handlers();

    SchemaShape shapes();

    /** The depth of effect automation being validated (an effect's damage.after rules and unarmored base never run). */
    int effectDepth();

    /** Runs {@code check} one effect level deeper. */
    <T> T inEffect(Supplier<T> check);

    /** Checks a nested automation block (an effect's, a feature's, an attachment's) as its own source; returns its declarations. */
    Declarations automation(JsonNode automation, String path, boolean inventory, Map<String, ValueType> parameters, String singleRulePath);

    /** Checks a step list; {@code topLevel} steps stand directly in a rule. */
    void steps(List<JsonNode> steps, String path, Context context, boolean topLevel);

    /** Checks a value against {@code expected} (null: any type) and returns its type. */
    ValueType value(JsonNode value, String path, Context context, ValueType expected);

    /** A resource reference of a step that writes it. */
    void resource(JsonNode ref, String path, Context context);

    void dice(JsonNode dice, String path, Context context);

    void arguments(JsonNode args, Map<String, ValueType> parameters, String path, Context context);

    /** Selection bounds; an expression-valued maximum must declare the largest value it can take. Returns the maximum. */
    double bounds(JsonNode step, String path, Context context, Double limit, String message);

    /** Explicit text substitutions: scalar values or bounded arrays of scalars, one for every placeholder of {@code text}. */
    void substitutions(JsonNode values, String text, String textPath, String at, Context context, List<String> builtin);

    /** Checks the steps of a called template where the call stands, once per template and context. */
    void templateContext(String id, JsonNode trigger, String path, Boolean inventory);
}
