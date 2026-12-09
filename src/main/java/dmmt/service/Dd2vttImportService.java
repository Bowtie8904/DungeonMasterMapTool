package dmmt.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dmmt.log.Log;
import dmmt.model.DmProject;
import dmmt.model.Tuning;

import dmmt.render.ImagePyramidBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public class Dd2vttImportService
{
    private static final Log LOG = Log.of(Dd2vttImportService.class);
    private final ObjectMapper mapper = JsonMappers.create();

    public DmProject importToProject(Path dd2vttFile, Path projectDirectory) throws IOException
    {
        return WorkScheduler.shared().run(WorkScheduler.Kind.IMAGE,
                () -> prepareProject(dd2vttFile, projectDirectory));
    }

    private DmProject prepareProject(Path dd2vttFile, Path projectDirectory) throws IOException
    {
        long startedAt = System.nanoTime();
        LOG.info("Importing dd2vtt map {}", dd2vttFile);
        JsonNode root;
        try
        {
            root = mapper.readTree(dd2vttFile.toFile());
        }
        catch (IOException ex)
        {
            LOG.error("Could not read dd2vtt file {}", dd2vttFile, ex);
            throw ex;
        }
        String baseName = stripExtension(dd2vttFile.getFileName().toString());
        Path importDir = projectDirectory.resolve("imports").resolve(baseName);
        Files.createDirectories(importDir);

        DmProject project = DmProject.builder().build();
        project.getMap().setSourceType("dd2vtt");
        project.getMap().setImageLayersLocked(true);
        project.getMap().setOriginalFileName(baseName);
        double pixelsPerGrid = resolvePixelsPerGrid(root);
        project.getMap().setGrid(DmProject.GridSpec.builder()
                                                   .pixelsPerCell(pixelsPerGrid)
                                                   .cellSizeFeet(resolveDouble(root, "cellSizeFeet", "cell_size_feet", 5))
                                                   .build());

        Path imagePath = WorkScheduler.shared().run(WorkScheduler.Kind.COPY,
                                                    () -> importImage(root, dd2vttFile, importDir));
        if (imagePath != null)
        {
            String rel = projectDirectory.relativize(imagePath).toString().replace('/', '\\');
            project.getMap().setImagePath(rel);
            addBaseLayer(project, imagePath, rel);
        }

        parseWalls(root, project, pixelsPerGrid);
        parseLights(root, project, pixelsPerGrid);
        List<PortalClassifier.Imported> portals = parsePortals(root, project, pixelsPerGrid);
        new FogService().ensureMask(project);
        PortalClassifier.classify(project, portals);
        if (Tuning.IMPORT_AUTO_LABEL_ROOMS.get())
        {
            RoomLabelService.addImportedRoomLabels(project);
        }
        LOG.info("Imported dd2vtt map {}: {} walls, {} lights, {} portals, {} px/cell ({} ms)", dd2vttFile,
                project.getWalls().size(), project.getLighting().getLights().size(),
                project.getInteractables().size(), pixelsPerGrid, (System.nanoTime() - startedAt) / 1_000_000);
        return project;
    }

    private void addBaseLayer(DmProject project, Path imagePath, String relPath) throws IOException
    {
        int[] size = ImagePyramidBuilder.requireDimensions(imagePath);
        project.getImageLayers().add(DmProject.ImageLayer.builder()
                                                         .id("base-" + UUID.randomUUID())
                                                         .path(relPath)
                                                         .width(size[0])
                                                         .height(size[1])
                                                         .build());
    }

    private Path importImage(JsonNode root, Path sourceDd2vtt, Path importDir) throws IOException
    {
        JsonNode imageNode = root.path("image");
        if (imageNode.isMissingNode() || imageNode.isNull() || !imageNode.isTextual())
        {
            LOG.warn("dd2vtt file {} has no usable image", sourceDd2vtt);
            return null;
        }

        String raw = imageNode.asText();
        if (raw.startsWith("data:image/") && raw.contains(";base64,"))
        {
            return decodeDataUrl(raw, importDir);
        }
        if (isLikelyRawBase64(raw))
        {
            return decodeBase64Image(raw, importDir);
        }

        Path imagePath = Path.of(raw);
        if (!imagePath.isAbsolute())
        {
            imagePath = sourceDd2vtt.getParent() != null ? sourceDd2vtt.getParent().resolve(imagePath).normalize() : imagePath;
        }
        if (!Files.isRegularFile(imagePath))
        {
            if (isLikelyRawBase64(raw))
            {
                return decodeBase64Image(raw, importDir);
            }
            throw new IOException("Map image does not exist: " + imagePath);
        }

        Path target = importDir.resolve(imagePath.getFileName());
        Files.copy(imagePath, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        return target;
    }

    private Path decodeDataUrl(String dataUrl, Path outputDir) throws IOException
    {
        String[] parts = dataUrl.split(",", 2);
        String meta = parts[0];
        String payload = parts.length > 1 ? parts[1] : "";
        String ext = "png";
        if (meta.contains("image/webp"))
        {
            ext = "webp";
        }
        else if (meta.contains("image/jpeg"))
        {
            ext = "jpg";
        }
        byte[] data = decode(payload);
        Path out = outputDir.resolve("map-image." + ext);
        Files.write(out, data);
        return out;
    }

    private Path decodeBase64Image(String base64Data, Path outputDir) throws IOException
    {
        byte[] data = decode(base64Data);
        String ext = guessImageExtension(data);
        Path out = outputDir.resolve("map-image." + ext);
        Files.write(out, data);
        return out;
    }

    private static byte[] decode(String payload) throws IOException
    {
        try
        {
            return Base64.getDecoder().decode(payload.replaceAll("[\\r\\n]", ""));
        }
        catch (IllegalArgumentException ex)
        {
            throw new IOException("Invalid base64 map image", ex);
        }
    }

    private boolean isLikelyRawBase64(String value)
    {
        if (value == null || value.length() < 64 || value.contains("\\"))
        {
            return false;
        }
        if (value.matches("^[A-Za-z]:.*"))
        {
            return false;
        }
        return value.matches("^[A-Za-z0-9+/=\\r\\n]+$");
    }

    private String guessImageExtension(byte[] data)
    {
        if (data.length >= 3 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF)
        {
            return "jpg";
        }
        if (data.length >= 8
                && (data[0] & 0xFF) == 0x89
                && data[1] == 0x50
                && data[2] == 0x4E
                && data[3] == 0x47)
        {
            return "png";
        }
        if (data.length >= 12
                && data[0] == 'R'
                && data[1] == 'I'
                && data[2] == 'F'
                && data[3] == 'F'
                && data[8] == 'W'
                && data[9] == 'E'
                && data[10] == 'B'
                && data[11] == 'P')
        {
            return "webp";
        }
        return "png";
    }

    private void parseWalls(JsonNode root, DmProject project, double pixelsPerGrid)
    {
        JsonNode los = root.path("line_of_sight");
        if (!los.isArray())
        {
            return;
        }

        for (JsonNode node : los)
        {
            if (node.isArray() && node.size() == 4 && node.get(0).isNumber())
            {
                project.getWalls().add(DmProject.WallSegment.builder()
                                                            .x1(toPixels(node.get(0).asDouble(), pixelsPerGrid))
                                                            .y1(toPixels(node.get(1).asDouble(), pixelsPerGrid))
                                                            .x2(toPixels(node.get(2).asDouble(), pixelsPerGrid))
                                                            .y2(toPixels(node.get(3).asDouble(), pixelsPerGrid))
                                                            .build());
                continue;
            }
            if (node.isArray() && node.size() >= 2 && node.get(0).isObject())
            {
                JsonNode first = node.get(0);
                JsonNode second = node.get(1);
                project.getWalls().add(DmProject.WallSegment.builder()
                                                            .x1(toPixels(first.path("x").asDouble(), pixelsPerGrid))
                                                            .y1(toPixels(first.path("y").asDouble(), pixelsPerGrid))
                                                            .x2(toPixels(second.path("x").asDouble(), pixelsPerGrid))
                                                            .y2(toPixels(second.path("y").asDouble(), pixelsPerGrid))
                                                            .build());
                if (node.size() > 2)
                {
                    JsonNode prev = second;
                    for (int i = 2; i < node.size(); i++)
                    {
                        JsonNode cur = node.get(i);
                        project.getWalls().add(DmProject.WallSegment.builder()
                                                                    .x1(toPixels(prev.path("x").asDouble(), pixelsPerGrid))
                                                                    .y1(toPixels(prev.path("y").asDouble(), pixelsPerGrid))
                                                                    .x2(toPixels(cur.path("x").asDouble(), pixelsPerGrid))
                                                                    .y2(toPixels(cur.path("y").asDouble(), pixelsPerGrid))
                                                                    .build());
                        prev = cur;
                    }
                }
            }
        }
    }

    private void parseLights(JsonNode root, DmProject project, double pixelsPerGrid)
    {
        JsonNode lights = root.path("lights");
        if (!lights.isArray())
        {
            return;
        }
        for (JsonNode node : lights)
        {
            JsonNode position = node.path("position");
            double x = position.path("x").isNumber() ? position.path("x").asDouble() : node.path("x").asDouble();
            double y = position.path("y").isNumber() ? position.path("y").asDouble() : node.path("y").asDouble();
            project.getLighting().getLights().add(DmProject.LightSource.builder()
                                                                       .id(node.path("id").asText("light-" + UUID.randomUUID()))
                                                                       .x(toPixels(x, pixelsPerGrid))
                                                                       .y(toPixels(y, pixelsPerGrid))
                                                                       .range(toPixels(resolveDouble(node, "range", "distance", 2.0), pixelsPerGrid))
                                                                       .color(parseDd2vttColor(node.path("color").asText(null)))
                                                                       .intensity(resolveDouble(node, "intensity", "brightness", 1.0))
                                                                       .castsShadows(node.path("shadows").asBoolean(true))
                                                                       // Map lamps light the scene but must not uncover fog on their own.
                                                                       .revealMode(DmProject.RevealMode.NONE)
                                                                       // dd2vtt has no flicker data; map lamps default to the Torch flicker preset (depth 0 = off).
                                                                       .flicker(DmProject.Flicker.builder().enabled(Tuning.DD2VTT_LIGHT_FLICKER.get() > 0)
                                                                                                 .strength(Tuning.DD2VTT_LIGHT_FLICKER.get())
                                                                                                 .speed(Tuning.DD2VTT_LIGHT_FLICKER_SPEED.get()).build())
                                                                       .build());
        }
    }

    /**
     * dd2vtt colors are AARRGGBB hex strings (e.g. "ffFFEDCF"). Returns "#RRGGBB".
     */
    static String parseDd2vttColor(String raw)
    {
        if (raw == null)
        {
            return "#FFD9A0";
        }
        String hex = raw.trim().replace("#", "");
        if (hex.length() == 8)
        {
            hex = hex.substring(2);
        }
        if (hex.length() != 6 || !hex.matches("[0-9a-fA-F]{6}"))
        {
            return "#FFD9A0";
        }
        return "#" + hex.toUpperCase(Locale.ROOT);
    }

    private List<PortalClassifier.Imported> parsePortals(JsonNode root, DmProject project, double pixelsPerGrid)
    {
        List<PortalClassifier.Imported> imported = new ArrayList<>();
        JsonNode portals = root.path("portals");
        if (!portals.isArray())
        {
            return imported;
        }
        for (JsonNode node : portals)
        {
            double[] line = portalLine(node.path("bounds"));
            if (line == null)
            {
                continue;
            }
            Boolean closed = node.path("closed").isBoolean() ? node.path("closed").asBoolean() : null;
            DmProject.Interactable portal = DmProject.Interactable.builder()
                                                                  .id(node.path("id").asText("portal-" + UUID.randomUUID()))
                                                                  .type(explicitPortalType(node))
                                                                  .x1(toPixels(line[0], pixelsPerGrid))
                                                                  .y1(toPixels(line[1], pixelsPerGrid))
                                                                  .x2(toPixels(line[2], pixelsPerGrid))
                                                                  .y2(toPixels(line[3], pixelsPerGrid))
                                                                  .state(closed == null || closed ? "closed" : "open")
                                                                  .blocksSightWhenClosed(true)
                                                                  .build();
            project.getInteractables().add(portal);
            imported.add(new PortalClassifier.Imported(portal, closed));
        }
        return imported;
    }

    /** Grid-unit line {x1, y1, x2, y2} from either bounds shape, or {@code null} when unreadable. */
    private static double[] portalLine(JsonNode bounds)
    {
        if (bounds.isArray() && bounds.size() == 2 && bounds.get(0).isObject())
        {
            return new double[]{bounds.get(0).path("x").asDouble(), bounds.get(0).path("y").asDouble(),
                    bounds.get(1).path("x").asDouble(), bounds.get(1).path("y").asDouble()};
        }
        if (bounds.isArray() && bounds.size() == 4)
        {
            return new double[]{bounds.get(0).asDouble(), bounds.get(1).asDouble(),
                    bounds.get(2).asDouble(), bounds.get(3).asDouble()};
        }
        return null;
    }

    /** "door" or "window" when the file names one (not part of the Universal VTT format), otherwise {@code null}. */
    private static String explicitPortalType(JsonNode node)
    {
        String type = node.path("type").asText("").trim().toLowerCase(Locale.ROOT);
        return "door".equals(type) || "window".equals(type) ? type : null;
    }

    private double resolvePixelsPerGrid(JsonNode root)
    {
        JsonNode resolutionNode = root.path("resolution");
        if (resolutionNode.isObject())
        {
            JsonNode nested = resolutionNode.path("pixels_per_grid");
            if (nested.isNumber())
            {
                return nested.asDouble();
            }
            nested = resolutionNode.path("pixelsPerGrid");
            if (nested.isNumber())
            {
                return nested.asDouble();
            }
        }
        return resolveDouble(root, "pixels_per_grid", "pixelsPerGrid", 100);
    }

    private double toPixels(double gridUnits, double pixelsPerGrid)
    {
        return gridUnits * pixelsPerGrid;
    }

    private double resolveDouble(JsonNode node, String firstKey, String secondKey, double fallback)
    {
        JsonNode first = node.path(firstKey);
        if (first.isNumber())
        {
            return first.asDouble();
        }
        JsonNode second = node.path(secondKey);
        if (second.isNumber())
        {
            return second.asDouble();
        }
        return fallback;
    }

    private String stripExtension(String filename)
    {
        int dot = filename.lastIndexOf('.');
        if (dot <= 0)
        {
            return filename;
        }
        return filename.substring(0, dot);
    }
}
