package dmmt.service;

import dmmt.model.DmProject;
import dmmt.model.Tuning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Dd2vttImportServiceTest {
    @TempDir
    Path tempDir;

    @Test
    void reportsMissingAndInvalidImageInsteadOfInventingDimensions() throws Exception {
        Path source = tempDir.resolve("bad.dd2vtt");
        Files.writeString(source, "{\"image\":\"missing.png\"}");
        var service = new Dd2vttImportService();
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> service.importToProject(source, tempDir.resolve("missing-project")));
        Files.writeString(tempDir.resolve("broken.png"), "broken image");
        Files.writeString(source, "{\"image\":\"broken.png\"}");
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> service.importToProject(source, tempDir.resolve("invalid-project")));
        Files.writeString(source, "{\"image\":\"data:image/png;base64,%%%\"}");
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> service.importToProject(source, tempDir.resolve("bad-base64")));
    }

    @Test
    void importsDd2vttWithImageLargerThanDefaultJacksonStringLimit() throws Exception {
        // Jackson's default max string length is 20,000,000 chars; exceed it with a valid base64 payload.
        BufferedImage buffered = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        ImageIO.write(buffered, "png", png);
        byte[] padded = java.util.Arrays.copyOf(png.toByteArray(), 16_000_000);
        String base64 = java.util.Base64.getEncoder().encodeToString(padded);
        assertTrue(base64.length() > 20_000_000);

        Path dd2vtt = tempDir.resolve("huge.dd2vtt");
        Files.writeString(dd2vtt, "{\"image\":\"" + base64 + "\",\"pixels_per_grid\":100}");
        Path projectDir = tempDir.resolve("project");
        Files.createDirectories(projectDir);

        DmProject project = new Dd2vttImportService().importToProject(dd2vtt, projectDir);

        assertTrue(Files.exists(projectDir.resolve(project.getMap().getImagePath())));
    }

    @Test
    void importsAndCopiesDd2vttDependencies() throws Exception {
        Path dd2vtt = writeSampleDd2vtt();
        Path projectDir = tempDir.resolve("project");
        Files.createDirectories(projectDir);

        Dd2vttImportService service = new Dd2vttImportService();
        DmProject project = service.importToProject(dd2vtt, projectDir);

        assertEquals("dd2vtt", project.getMap().getSourceType());
        assertEquals(Boolean.TRUE, project.getMap().getImageLayersLocked());
        assertTrue(Files.notExists(projectDir.resolve("imports").resolve("encounter").resolve("encounter.dd2vtt")));
        assertFalse(project.getImageLayers().isEmpty());
        assertEquals(120, project.getImageLayers().getFirst().getWidth());
        assertEquals(80, project.getImageLayers().getFirst().getHeight());
        assertEquals(1, project.getWalls().size());
        assertEquals(1, project.getLighting().getLights().size());
        assertEquals(1, project.getInteractables().size());
        assertTrue(project.getLighting().getLights().get(0).getFlicker().isEnabled());
    }

    @Test
    void zeroImportFlickerDepthTurnsFlickerOff() throws Exception {
        Path dd2vtt = writeSampleDd2vtt();
        Path projectDir = tempDir.resolve("project");
        Files.createDirectories(projectDir);
        Tuning.apply(key -> "import.dd2vtt.lightFlicker".equals(key) ? "0" : null);
        try {
            DmProject project = new Dd2vttImportService().importToProject(dd2vtt, projectDir);
            assertFalse(project.getLighting().getLights().get(0).getFlicker().isEnabled());
        } finally {
            Tuning.reset();
        }
    }

    // Rooms A (1..5 x 1..5), B (5..9 x 1..5), closet C (9..11 x 1..3) and shed D (11..13 x 1..3), in grid units;
    // the yard portal stands alone outside. Each closet/shed has exactly one portal.
    private static final String ROOM_WALLS = "[[1,1,5,1],[5,1,9,1],[9,1,11,1],[11,1,13,1],[1,5,5,5],[5,5,9,5],"
            + "[1,1,1,5],[5,1,5,5],[9,1,9,5],[11,1,11,3],[13,1,13,3],[9,3,13,3]]";

    private static String roomPortals(boolean ab, boolean aOut, boolean aOut2, boolean bOut, boolean bc, boolean dOut,
                                      boolean yard) {
        return "[" + portal("ab", 5, 2.5, 5, 3.5, ab) + "," + portal("aOut", 2.5, 5, 3.5, 5, aOut) + ","
                + portal("aOut2", 1, 2.5, 1, 3.5, aOut2) + "," + portal("bOut", 6.5, 1, 7.5, 1, bOut) + ","
                + portal("bc", 9, 1.5, 9, 2.5, bc) + "," + portal("dOut", 11.5, 1, 12.5, 1, dOut) + ","
                + portal("yard", 12, 7, 12, 8, yard) + "]";
    }

    private static String portal(String id, double x1, double y1, double x2, double y2, boolean closed) {
        return "{\"id\":\"" + id + "\",\"bounds\":[{\"x\":" + x1 + ",\"y\":" + y1 + "},{\"x\":" + x2 + ",\"y\":" + y2
                + "}],\"closed\":" + closed + ",\"freestanding\":false}";
    }

    private DmProject importRooms(String portals) throws Exception {
        Path sourceDir = tempDir.resolve("rooms");
        Files.createDirectories(sourceDir);
        ImageIO.write(new BufferedImage(1400, 1000, BufferedImage.TYPE_INT_ARGB), "png", sourceDir.resolve("map.png").toFile());
        Path dd2vtt = sourceDir.resolve("rooms.dd2vtt");
        Files.writeString(dd2vtt, "{\"image\":\"map.png\",\"resolution\":{\"pixels_per_grid\":100},\"line_of_sight\":"
                + ROOM_WALLS + ",\"portals\":" + portals + "}");
        Path projectDir = tempDir.resolve("rooms-project");
        Files.createDirectories(projectDir);
        return new Dd2vttImportService().importToProject(dd2vtt, projectDir);
    }

    private static String typeAndState(DmProject project, String id) {
        DmProject.Interactable portal = project.getInteractables().stream().filter(p -> id.equals(p.getId())).findFirst()
                .orElseThrow();
        return portal.getType() + " " + portal.getState();
    }

    @Test
    void closedFlagDecidesDoorsAndWindowsWhenItVaries() throws Exception {
        DmProject project = importRooms(roomPortals(true, false, false, true, false, true, false));

        assertEquals("door closed", typeAndState(project, "ab"));
        assertEquals("window open", typeAndState(project, "aOut"));
        assertEquals("window open", typeAndState(project, "aOut2"));
        assertEquals("door closed", typeAndState(project, "bOut"));
        assertEquals("door open", typeAndState(project, "bc"), "open portal that is the closet's only way in");
        assertEquals("door closed", typeAndState(project, "dOut"));
        assertEquals("window open", typeAndState(project, "yard"));
    }

    @Test
    void roomLayoutDecidesWhenClosedFlagIsTheSameEverywhere() throws Exception {
        DmProject project = importRooms(roomPortals(true, true, true, true, true, true, true));

        assertEquals("door closed", typeAndState(project, "ab"), "between two rooms");
        assertEquals("window open", typeAndState(project, "aOut"), "room to outside");
        assertEquals("window open", typeAndState(project, "aOut2"), "room to outside");
        assertEquals("window open", typeAndState(project, "bOut"), "room with several portals to outside");
        assertEquals("door closed", typeAndState(project, "bc"), "between two rooms");
        assertEquals("door closed", typeAndState(project, "dOut"), "only portal of the shed");
        assertEquals("door closed", typeAndState(project, "yard"), "no room on either side");
    }

    @Test
    void explicitPortalTypeIsKept() throws Exception {
        String portals = roomPortals(true, false, false, true, false, true, false)
                .replace("\"id\":\"ab\",", "\"id\":\"ab\",\"type\":\"window\",");
        DmProject project = importRooms(portals);

        assertEquals("window closed", typeAndState(project, "ab"));
    }

    private Path writeSampleDd2vtt() throws Exception {
        Path sourceDir = tempDir.resolve("usb");
        Files.createDirectories(sourceDir);

        Path image = sourceDir.resolve("map.png");
        BufferedImage buffered = new BufferedImage(120, 80, BufferedImage.TYPE_INT_ARGB);
        ImageIO.write(buffered, "png", image.toFile());

        Path dd2vtt = sourceDir.resolve("encounter.dd2vtt");
        String json = """
                {
                  "image":"map.png",
                  "pixels_per_grid":140,
                  "line_of_sight":[[0,0,10,10]],
                  "lights":[{"id":"l1","x":5,"y":6,"range":90}],
                  "portals":[{"id":"d1","type":"door","bounds":[1,2,3,4],"closed":true}]
                }
                """;
        Files.writeString(dd2vtt, json);
        return dd2vtt;
    }
}
