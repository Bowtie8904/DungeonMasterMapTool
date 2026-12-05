package dmmt.online.automation;

import dmmt.online.text.TextTemplates;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** The host's text fields and placeholders (also used by the validator) must equal the browser's lists in web/src/automation/validate/texts.ts. */
class TextListsDriftTest {
    private static List<String> browserList(String source, String name) {
        Matcher declaration = Pattern.compile("export const " + name + "\\b[^=]*=\\s*\\[([^\\]]*)\\]").matcher(source);
        assertTrue(declaration.find(), name + " not found in web/src/automation/validate/texts.ts");
        List<String> values = new ArrayList<>();
        Matcher literal = Pattern.compile("'([^']*)'").matcher(declaration.group(1));
        while (literal.find()) values.add(literal.group(1));
        assertFalse(values.isEmpty(), name);
        return values;
    }

    @Test
    void textFieldsAndPlaceholdersMatchTheBrowserValidator() throws Exception {
        String source = Files.readString(Path.of("web", "src", "automation", "validate", "texts.ts"));
        assertEquals(browserList(source, "TEXT_FIELDS"), TextTemplates.FIELDS);
        assertEquals(browserList(source, "TEXT_PLACEHOLDERS"), TextTemplates.NAMES);
    }
}
