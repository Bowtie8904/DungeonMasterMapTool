package dmmt.online.automation;

import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class SchemaShapeTest {
    private static boolean jsDot(char c) {
        return c != '\n' && c != '\r' && c != 0x2028 && c != 0x2029;
    }

    @Test
    void translatedClassesMatchEcmaScriptForEveryCodeUnit() {
        Pattern space = Pattern.compile(SchemaShape.javaRegex("^\\s$"));
        Pattern nonSpace = Pattern.compile(SchemaShape.javaRegex("^\\S$"));
        Pattern inClass = Pattern.compile(SchemaShape.javaRegex("^[\\sx]$"));
        Pattern dot = Pattern.compile(SchemaShape.javaRegex("^.$"));
        Pattern digit = Pattern.compile(SchemaShape.javaRegex("^\\d$"));
        Pattern word = Pattern.compile(SchemaShape.javaRegex("^\\w$"));
        for (char c = 0; c < Character.MAX_VALUE; c++) {
            if (Character.isSurrogate(c)) continue;
            String text = String.valueOf(c);
            assertEquals(Js.isSpace(c), space.matcher(text).find(), "\\s U+" + Integer.toHexString(c));
            assertEquals(!Js.isSpace(c), nonSpace.matcher(text).find(), "\\S U+" + Integer.toHexString(c));
            assertEquals(Js.isSpace(c) || c == 'x', inClass.matcher(text).find(), "[\\sx] U+" + Integer.toHexString(c));
            assertEquals(jsDot(c), dot.matcher(text).find(), ". U+" + Integer.toHexString(c));
            assertEquals(c >= '0' && c <= '9', digit.matcher(text).find(), "\\d U+" + Integer.toHexString(c));
            assertEquals(c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_',
                    word.matcher(text).find(), "\\w U+" + Integer.toHexString(c));
        }
        assertTrue(dot.matcher("😀").find(), "with the u flag, . matches one astral code point");
    }

    @Test
    void endAnchorAndClassLiteralsFollowEcmaScript() {
        Pattern id = Pattern.compile(SchemaShape.javaRegex("^[A-Za-z0-9_-]{1,128}$"));
        assertTrue(id.matcher("abc").find());
        assertFalse(id.matcher("abc\n").find(), "JavaScript $ does not match before a final line break");
        Pattern literals = Pattern.compile(SchemaShape.javaRegex("^[[&&]+$"));
        assertTrue(literals.matcher("[&&[").find());
        assertFalse(literals.matcher("a").find());
    }

    @Test
    void unverifiedConstructsAreRejectedNotPassedThrough() {
        for (String pattern : new String[]{"\\bword", "\\p{L}", "[\\S]", "\\1", "[abc", "a\\"})
            assertThrows(IllegalStateException.class, () -> SchemaShape.javaRegex(pattern), pattern);
    }
}
