package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The host's part of the "add a step type" checklist (docs/DEVELOPMENT.md): every step type of the shared JSON Schema has a
 * check in {@link StepChecks}, and the table has no other types. Mirrors web/src/automation-v2/step-types.test.ts.
 */
class StepChecksTest {
    private static List<String> schemaSteps() throws Exception {
        try (InputStream in = StepChecksTest.class.getResourceAsStream("/daggerheart/automation-v2.schema.json")) {
            assertNotNull(in, "automation-v2.schema.json");
            JsonNode types = new ObjectMapper().readTree(in).at("/$defs/step/properties/type/enum");
            List<String> steps = new ArrayList<>();
            types.forEach(type -> steps.add(type.textValue()));
            return steps;
        }
    }

    @Test
    void everySchemaStepTypeHasACheck() throws Exception {
        List<String> steps = schemaSteps();
        assertTrue(steps.size() > 80, "the schema lists the step types");
        assertEquals(List.of(), steps.stream().filter(type -> !StepChecks.CHECKS.containsKey(type)).toList(),
                "schema step types without a check in StepChecks");
        for (String type : steps) assertNotNull(StepChecks.CHECKS.get(type), type);
    }

    @Test
    void theTableHasNoUnknownStepTypes() throws Exception {
        List<String> steps = schemaSteps();
        assertEquals(List.of(), StepChecks.CHECKS.keySet().stream().filter(type -> !steps.contains(type)).toList(),
                "StepChecks types the schema does not declare");
    }
}
