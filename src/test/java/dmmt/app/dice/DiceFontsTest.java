package dmmt.app.dice;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiceFontsTest {
    @Test
    void knowsTheFontsOfDieDesignsAndFallsBackToTheDefault() {
        assertEquals(Set.copyOf(dmmt.online.dice.DieDesign.FONTS), DiceFonts.LOOKS.keySet());
        assertTrue(DiceFonts.known("roadrage"));
        assertFalse(DiceFonts.known("comic"));
        assertFalse(DiceFonts.known(null));
        assertSame(DiceFonts.DEFAULT, DiceFonts.look(null));
        assertSame(DiceFonts.DEFAULT, DiceFonts.look("comic"));
        assertEquals(0.78, DiceFonts.look("roadrage").scale());
    }

    @Test
    void bundledFontsComeFromTheWebClient() {
        // /web on the classpath is the built web client, which copies web/public.
        for (DiceFonts.Look look : DiceFonts.LOOKS.values()) {
            if (look.resource() == null) continue;
            Path file = Path.of("web/public" + look.resource().substring("/web".length()));
            assertTrue(Files.isRegularFile(file), file.toString());
        }
    }
}
