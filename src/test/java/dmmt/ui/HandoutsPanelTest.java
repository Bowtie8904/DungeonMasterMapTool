package dmmt.ui;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HandoutsPanelTest {
    @Test
    void encodesCopiedPixelsAsPngWithoutJavaFx() throws IOException {
        int[] argb = {0xFFFF0000, 0x8000FF00, 0x000000FF, 0xFFFFFFFF, 0xFF000000, 0xFF123456};
        byte[] png = HandoutsPanel.png(new HandoutsPanel.Pixels(3, 2, argb));
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(3, decoded.getWidth());
        assertEquals(2, decoded.getHeight());
        assertEquals(0xFFFF0000, decoded.getRGB(0, 0));
        assertEquals(0x8000FF00, decoded.getRGB(1, 0));
        assertEquals(0xFF123456, decoded.getRGB(2, 1));
        assertThrows(IOException.class, () -> HandoutsPanel.png(new HandoutsPanel.Pixels(0, 0, new int[0])));
    }

    @Test
    void fileNamesLoseOnlyTheirExtension() {
        assertEquals("Cave map", HandoutsPanel.baseName("Cave map.png"));
        assertEquals("archive.tar", HandoutsPanel.baseName("archive.tar.gz"));
        assertEquals(".hidden", HandoutsPanel.baseName(".hidden"));
    }
}
