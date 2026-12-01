package dmmt.online.automation;

import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class SchemaShapeTest {
    /**
     * ECMAScript WhiteSpace and LineTerminator code points (ECMA-262: TAB, VT, FF, SP, ZWNBSP, the Unicode category Zs,
     * then LF, CR, LS, PS), listed independently of the implementation under test.
     */
    private static final int[] JS_SPACE = {0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0xA0, 0x1680, 0x2000, 0x2001, 0x2002, 0x2003,
            0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF};

    private static boolean jsSpace(char c) {
        for (int space : JS_SPACE) if (space == c) return true;
        return false;
    }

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
            assertEquals(jsSpace(c), Js.isSpace(c), "Js.isSpace U+" + Integer.toHexString(c));
            assertEquals(jsSpace(c), space.matcher(text).find(), "\\s U+" + Integer.toHexString(c));
            assertEquals(!jsSpace(c), nonSpace.matcher(text).find(), "\\S U+" + Integer.toHexString(c));
            assertEquals(jsSpace(c) || c == 'x', inClass.matcher(text).find(), "[\\sx] U+" + Integer.toHexString(c));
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
    void supportedGroupsAndQuantifiersTranslate() {
        assertTrue(Pattern.compile(SchemaShape.javaRegex("^(?:ab)+?c{1,2}(?=d)(?!e)d*$")).matcher("ababcd").find());
        assertTrue(Pattern.compile(SchemaShape.javaRegex("^a{2,}$")).matcher("aaa").find());
    }

    @Test
    void unverifiedConstructsAreRejectedNotPassedThrough() {
        for (String pattern : new String[]{"\\bword", "\\p{L}", "[\\S]", "\\1", "[abc", "a\\", "(?i)a", "(?<n>a)",
                "a*+", "a++", "a?+", "a{2}+", "a*??", "a{", "a}", "{1}x}", "a{x}"})
            assertThrows(IllegalStateException.class, () -> SchemaShape.javaRegex(pattern), pattern);
    }
}
