package dmmt.service;

import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiLevelServiceTest {
    @Test
    void multilevelThumbnailSkipsImageUnchangedSavesAndRecoversMissingPackageThumbnail() throws IOException {
        Path file = createTower().manifestFile();
        MultiLevelService.LoadedLevel loaded = service.loadLevel(file, null);
        Path thumbnail = ThumbnailService.thumbnailFile(file);
        var marker = java.nio.file.attribute.FileTime.fromMillis(123456789000L);
        Files.setLastModifiedTime(thumbnail, marker);
        loaded.project().getLighting().setTimeOfDayPreset("NIGHT");
        service.saveLevel(file, loaded.level().getId(), loaded.project());
        assertEquals(marker, Files.getLastModifiedTime(thumbnail));
        Files.delete(thumbnail);
        service.saveLevel(file, loaded.level().getId(), loaded.project());
        assertTrue(Files.isRegularFile(thumbnail));
    }
    @Test
    void prospectiveLevelAppliesSharedSettingsWithoutChangingLastOpenedOrFrozenState() throws IOException {
        Path file = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(file);
        MultiLevelService.LoadedLevel first = service.loadLevel(file, manifest.getLevels().getFirst().getId());
        first.project().getViews().getDmCamera().setZoom(2.5);
        first.project().getLighting().setTimeOfDayPreset("NIGHT");
        service.saveLevel(file, first.level().getId(), first.project());
        DmProject frozen = projectService.copy(first.project());
        byte[] before = Files.readAllBytes(file);
        String otherId = manifest.getLevels().get(1).getId();
        MultiLevelService.LoadedLevel prospective = service.loadLevelForPreparation(file, otherId);
        org.junit.jupiter.api.Assertions.assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(first.level().getId(), service.loadManifest(file).getCurrentLevelId());
        assertEquals(2.5, prospective.project().getViews().getDmCamera().getZoom());
        assertEquals("NIGHT", prospective.project().getLighting().getTimeOfDayPreset());
        prospective.project().getLighting().setTimeOfDayPreset("DAY");
        assertEquals("NIGHT", frozen.getLighting().getTimeOfDayPreset());
        service.activateLevel(file, prospective);
        assertEquals(otherId, service.loadManifest(file).getCurrentLevelId());
    }

    @Test
    void inactiveLevelSavePersistsChangesWithoutOverwritingTheActiveLevelOrManifest() throws IOException {
        Path file = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(file);
        String playerId = manifest.getLevels().getFirst().getId();
        String dmId = manifest.getLevels().get(1).getId();
        DmProject player = service.loadLevel(file, playerId).project();
        DmProject dm = service.loadLevel(file, dmId).project();
        dm.getLighting().setTimeOfDayPreset("NIGHT");
        service.saveLevel(file, dmId, dm);
        byte[] manifestBefore = Files.readAllBytes(file);
        byte[] thumbnailBefore = Files.readAllBytes(ThumbnailService.thumbnailFile(file));

        player.getMap().setRotationQuarterTurns(3);
        player.getLighting().setTimeOfDayPreset("DAY");
        service.saveInactiveLevel(file, playerId, player);

        org.junit.jupiter.api.Assertions.assertArrayEquals(manifestBefore, Files.readAllBytes(file));
        org.junit.jupiter.api.Assertions.assertArrayEquals(thumbnailBefore,
                Files.readAllBytes(ThumbnailService.thumbnailFile(file)));
        assertEquals(dmId, service.loadManifest(file).getCurrentLevelId());
        DmProject reloaded = service.loadLevelForPreparation(file, playerId).project();
        assertEquals(3, reloaded.getMap().getRotationQuarterTurns());
        assertEquals("NIGHT", reloaded.getLighting().getTimeOfDayPreset());
    }

    @Test
    void inactiveLevelSaveRejectsMissingLevelWithoutChangingTheManifest() throws IOException {
        Path file = createTower().manifestFile();
        byte[] before = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> service.saveInactiveLevel(file, "missing", DmProject.builder().build()));
        org.junit.jupiter.api.Assertions.assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    void lightningIntervalIsSharedAcrossLevelsWithoutAliasing() {
        DmProject first = DmProject.builder().build();
        first.getWeather().setType("thunderstorm");
        first.getWeather().setLightningIntervalSeconds(23);
        MultiLevelManifest.SharedSettings shared = MultiLevelService.captureShared(first);
        first.getWeather().setLightningIntervalSeconds(60);
        DmProject second = DmProject.builder().build();
        service.applyShared(shared, second);
        assertEquals("thunderstorm", second.getWeather().getType());
        assertEquals(23, second.getWeather().getLightningIntervalSeconds());
        second.getWeather().setLightningIntervalSeconds(5);
        assertEquals(23, shared.getWeather().getLightningIntervalSeconds());
    }

    @Test
    void apiIndexesMultilevelPackageOnlyAndCopyRenewsPackageAndLevelIdentities() throws IOException {
        Path file = createTower().manifestFile();
        MultiLevelManifest before = service.loadManifest(file);
        service.loadLevel(file, before.getLevels().get(1).getId());
        before = service.loadManifest(file);
        assertTrue(ProjectService.isValidId(before.getId()));
        List<MapLibraryService.ApiMap> maps = library.listApiMaps();
        assertEquals(1, maps.size());
        assertTrue(maps.getFirst().multilevel());
        assertEquals(before.getId(), maps.getFirst().id());
        Path sourceLevel = MultiLevelService.levelFile(file, before.getLevels().getFirst());
        assertTrue(library.findApiMap(sourceLevel).isEmpty());
        Path copyFile = library.copy(library.scan().children().getFirst()).createdMap();
        MultiLevelManifest copy = service.loadManifest(copyFile);
        assertFalse(before.getId().equals(copy.getId()));
        assertEquals(1, copy.indexOf(copy.getCurrentLevelId()));
        for (int i = 0; i < before.getLevels().size(); i++) {
            assertFalse(before.getLevels().get(i).getId().equals(copy.getLevels().get(i).getId()));
            String sourceId = projectService.load(MultiLevelService.levelFile(file, before.getLevels().get(i))).getId();
            String copyId = projectService.load(MultiLevelService.levelFile(copyFile, copy.getLevels().get(i))).getId();
            assertTrue(ProjectService.isValidId(sourceId));
            assertFalse(sourceId.equals(copyId));
        }
        assertEquals(file, library.resolveApiMap(before.getId()).orElseThrow().path());
    }

    @Test
    void apiIndexPersistsLegacyManifestIdWithoutRewritingLevels() throws IOException {
        Path file = createTower().manifestFile();
        var json = JsonMappers.create().readTree(file.toFile());
        ((com.fasterxml.jackson.databind.node.ObjectNode) json).remove("id");
        JsonMappers.create().writeValue(file.toFile(), json);
        String id = library.listApiMaps().getFirst().id();
        assertEquals(id, service.loadManifest(file).getId());
        assertEquals(id, library.resolveApiMap(id).orElseThrow().id());
    }

    @Test
    void manifestSavesSucceedWhileAnotherThreadReadsTheManifest() throws Exception {
        Path file = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(file);
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        var readFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        Thread reader = new Thread(() -> {
            while (!stop.get()) {
                try {
                    assertEquals(2, service.loadManifest(file).getLevels().size());
                    reads.incrementAndGet();
                } catch (Throwable failure) {
                    readFailure.set(failure);
                    return;
                }
            }
        }, "manifest-reader");
        reader.start();
        try {
            for (int i = 0; i < 300; i++) {
                manifest.setCurrentLevelId(manifest.getLevels().get(i % 2).getId());
                service.saveManifest(file, manifest);
            }
        } finally {
            stop.set(true);
            reader.join(10_000);
        }
        assertNull(readFailure.get(), () -> "A concurrent manifest read failed: " + readFailure.get());
        assertTrue(reads.get() > 0);
        assertEquals(manifest.getLevels().get(1).getId(), service.loadManifest(file).getCurrentLevelId());
    }

    @TempDir
    Path tempDir;

    private Path root;
    private Path sources;
    private ProjectService projectService;
    private MapLibraryService library;
    private MultiLevelService service;

    @BeforeEach
    void setUp() throws IOException {
        root = tempDir.resolve("library");
        sources = tempDir.resolve("sources");
        Files.createDirectories(root);
        Files.createDirectories(sources);
        projectService = new ProjectService();
        library = new MapLibraryService(root, projectService);
        service = library.multiLevels();
    }

    private Path dd2vtt(String name, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        Path file = sources.resolve(name + ".dd2vtt");
        Files.writeString(file, "{\"image\":\"" + Base64.getEncoder().encodeToString(png.toByteArray())
                + "\",\"resolution\":{\"pixels_per_grid\":10}}");
        return file;
    }

    private static MultiLevelService.PlanItem item(MultiLevelService.Source source, String name) {
        return new MultiLevelService.PlanItem(source, name);
    }

    private MultiLevelService.ApplyResult createTower() throws IOException {
        return service.create(root, "Tower", List.of(
                item(new MultiLevelService.Dd2vtt(dd2vtt("tower_00", 40, 20)), "Ground"),
                item(new MultiLevelService.Dd2vtt(dd2vtt("tower_01", 30, 30)), "First")), null);
    }

    private List<MultiLevelService.PlanItem> keepAll(MultiLevelManifest manifest) {
        List<MultiLevelService.PlanItem> plan = new ArrayList<>();
        for (MultiLevelManifest.Level level : manifest.getLevels()) {
            plan.add(item(new MultiLevelService.Existing(level.getId()), level.getName()));
        }
        return plan;
    }

    @Test
    void createImportsLevelsAndAppearsAsOneMapInTheLibrary() throws IOException {
        Path manifestFile = createTower().manifestFile();

        assertEquals(root.resolve("Tower").resolve("Tower.dmlevels"), manifestFile);
        MultiLevelManifest manifest = service.loadManifest(manifestFile);
        assertEquals(List.of("Ground", "First"), manifest.getLevels().stream().map(MultiLevelManifest.Level::getName).toList());
        assertNull(manifest.getCurrentLevelId());
        assertNotNull(manifest.getShared());
        for (MultiLevelManifest.Level level : manifest.getLevels()) {
            assertTrue(Files.isRegularFile(MultiLevelService.levelFile(manifestFile, level)));
        }
        assertTrue(Files.isRegularFile(manifestFile.resolveSibling(ThumbnailService.FILE_NAME)));

        MapLibraryService.Entry scanned = library.scan();
        assertEquals(1, scanned.children().size());
        MapLibraryService.Entry entry = scanned.children().get(0);
        assertTrue(entry.isMap());
        assertTrue(entry.isMultiLevel());
        assertEquals("Tower", entry.name());
        assertEquals(manifestFile, entry.mapFile());
    }

    @Test
    void failedImportCreatesNothing() throws IOException {
        Path broken = sources.resolve("broken.dd2vtt");
        Files.writeString(broken, "not json");
        assertThrows(IOException.class, () -> service.create(root, "Tower", List.of(
                item(new MultiLevelService.Dd2vtt(dd2vtt("ok", 10, 10)), "Ok"),
                item(new MultiLevelService.Dd2vtt(broken), "Broken")), null));
        assertFalse(Files.exists(root.resolve("Tower")));
    }

    @Test
    void firstOpenStartsOnLowestLevelAndSavingRemembersTheLevel() throws IOException {
        Path manifestFile = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(manifestFile);
        String ground = manifest.getLevels().get(0).getId();
        String first = manifest.getLevels().get(1).getId();

        MultiLevelService.LoadedLevel loaded = service.loadLevel(manifestFile, null);
        assertEquals(ground, loaded.level().getId());

        MultiLevelService.LoadedLevel upper = service.loadLevel(manifestFile, first);
        service.saveLevel(manifestFile, first, upper.project());

        assertEquals(first, service.loadManifest(manifestFile).getCurrentLevelId());
        assertEquals(first, service.loadLevel(manifestFile, null).level().getId());
    }

    @Test
    void sharedSettingsFollowAcrossLevelsButRotationAndCameraStayPerLevel() throws IOException {
        Path manifestFile = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(manifestFile);
        String ground = manifest.getLevels().get(0).getId();
        String first = manifest.getLevels().get(1).getId();

        DmProject groundProject = service.loadLevel(manifestFile, ground).project();
        groundProject.getLighting().setTimeOfDayPreset("NIGHT");
        groundProject.getLighting().putAmbientBrightness("NIGHT", 0.3);
        groundProject.setWeather(DmProject.WeatherState.builder().type("rain").intensity(0.7).build());
        groundProject.getMap().setImageLayersLocked(false);
        groundProject.getFog().setEnabled(false);
        groundProject.getViews().setPlayerZoomStep(1.0);
        groundProject.setTextLayerVisible(false);
        groundProject.getViews().getDmCamera().setX(1234);
        new MapRotationService().rotateClockwise(groundProject);
        service.saveLevel(manifestFile, ground, groundProject);

        var legacyManifest = (com.fasterxml.jackson.databind.node.ObjectNode)
                JsonMappers.create().readTree(manifestFile.toFile());
        ((com.fasterxml.jackson.databind.node.ObjectNode) legacyManifest.get("shared"))
                .put("rotationQuarterTurns", 2);
        JsonMappers.create().writeValue(manifestFile.toFile(), legacyManifest);

        DmProject firstProject = service.loadLevel(manifestFile, first).project();
        assertEquals("NIGHT", firstProject.getLighting().getTimeOfDayPreset());
        assertEquals(0.3, firstProject.getLighting().ambientBrightnessFor("NIGHT"), 1e-9);
        assertEquals("rain", firstProject.getWeather().getType());
        assertEquals(0.7, firstProject.getWeather().getIntensity(), 1e-9);
        assertFalse(firstProject.getMap().imageLayersLockedOrDefault());
        assertFalse(firstProject.getFog().isEnabled());
        assertEquals(1.0, firstProject.getViews().getPlayerZoomStep(), 1e-9);
        assertFalse(firstProject.isTextLayerVisible());
        assertEquals(0, firstProject.getMap().getRotationQuarterTurns());
        assertEquals(0, firstProject.getImageLayers().get(0).getRotationDeg(), 1e-9);
        assertTrue(firstProject.getViews().getDmCamera().getX() != 1234);

        new MapRotationService().rotateCounterClockwise(firstProject);
        service.saveLevel(manifestFile, first, firstProject);
        assertEquals(1, service.loadLevel(manifestFile, ground).project().getMap().getRotationQuarterTurns());
        assertEquals(3, service.loadLevel(manifestFile, first).project().getMap().getRotationQuarterTurns());
    }

    @Test
    void applyInsertsAnywhereRenamesReordersAndRemoves() throws IOException {
        Path manifestFile = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(manifestFile);
        MultiLevelManifest.Level ground = manifest.getLevels().get(0);
        MultiLevelManifest.Level first = manifest.getLevels().get(1);

        service.apply(manifestFile, List.of(
                item(new MultiLevelService.Existing(ground.getId()), "Cellar"),
                item(new MultiLevelService.Empty(), "Middle"),
                item(new MultiLevelService.Existing(first.getId()), "Top")), null);
        MultiLevelManifest changed = service.loadManifest(manifestFile);
        assertEquals(List.of("Cellar", "Middle", "Top"), changed.getLevels().stream().map(MultiLevelManifest.Level::getName).toList());
        assertEquals(ground.getId(), changed.getLevels().get(0).getId());
        assertEquals(first.getId(), changed.getLevels().get(2).getId());

        MultiLevelManifest.Level middle = changed.getLevels().get(1);
        MultiLevelService.ApplyResult result = service.apply(manifestFile, List.of(
                item(new MultiLevelService.Existing(first.getId()), "Top"),
                item(new MultiLevelService.Existing(middle.getId()), "Middle")), null);
        assertEquals(List.of(ground.getId()), result.removedLevelIds());
        assertFalse(Files.exists(manifestFile.getParent().resolve(ground.getFolder())));
        assertEquals(List.of(first.getId(), middle.getId()),
                service.loadManifest(manifestFile).getLevels().stream().map(MultiLevelManifest.Level::getId).toList());
    }

    @Test
    void removingTheCurrentLevelPicksTheNearestRemainingLevel() throws IOException {
        Path manifestFile = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(manifestFile);
        MultiLevelManifest.Level ground = manifest.getLevels().get(0);
        MultiLevelManifest.Level first = manifest.getLevels().get(1);
        service.apply(manifestFile, List.of(
                item(new MultiLevelService.Existing(ground.getId()), "Ground"),
                item(new MultiLevelService.Existing(first.getId()), "First"),
                item(new MultiLevelService.Empty(), "Roof")), null);
        service.saveLevel(manifestFile, first.getId(), service.loadLevel(manifestFile, first.getId()).project());
        String roof = service.loadManifest(manifestFile).getLevels().get(2).getId();

        service.apply(manifestFile, List.of(
                item(new MultiLevelService.Existing(ground.getId()), "Ground"),
                item(new MultiLevelService.Existing(roof), "Roof")), null);

        assertEquals(ground.getId(), service.loadManifest(manifestFile).getCurrentLevelId());
    }

    @Test
    void oneLevelLeftTurnsTheMultilevelMapIntoAnOrdinaryMap() throws IOException {
        Path manifestFile = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(manifestFile);
        MultiLevelManifest.Level first = manifest.getLevels().get(1);
        Path firstFile = MultiLevelService.levelFile(manifestFile, first);
        DmProject ground = service.loadLevel(manifestFile, manifest.getLevels().get(0).getId()).project();
        ground.getLighting().setTimeOfDayPreset("NIGHT");
        service.saveLevel(manifestFile, manifest.getLevels().get(0).getId(), ground);

        MultiLevelService.ApplyResult result = service.apply(manifestFile,
                List.of(item(new MultiLevelService.Existing(first.getId()), "First")), null);

        Path collapsed = root.resolve("Tower").resolve("Tower.dmmap");
        assertNull(result.manifestFile());
        assertEquals(collapsed, result.collapsedMap());
        assertEquals(collapsed, result.movedMaps().get(firstFile));
        assertTrue(Files.isRegularFile(collapsed));
        assertFalse(Files.exists(manifestFile));
        assertFalse(Files.exists(collapsed.resolveSibling(MultiLevelService.LEVELS_DIR)));
        assertEquals("NIGHT", projectService.load(collapsed).getLighting().getTimeOfDayPreset());
        MapLibraryService.Entry entry = library.scan().children().get(0);
        assertFalse(entry.isMultiLevel());
        assertEquals(collapsed, entry.mapFile());
    }

    @Test
    void movedOutLevelsBecomeMapsNextToTheMultilevelMap() throws IOException {
        Path manifestFile = service.create(root, "Tower", List.of(
                item(new MultiLevelService.Dd2vtt(dd2vtt("tower_00", 40, 20)), "Ground"),
                item(new MultiLevelService.Dd2vtt(dd2vtt("tower_01", 30, 30)), "First"),
                item(new MultiLevelService.Empty(), "Roof")), null).manifestFile();
        MultiLevelManifest manifest = service.loadManifest(manifestFile);
        MultiLevelManifest.Level ground = manifest.getLevels().get(0);
        MultiLevelManifest.Level first = manifest.getLevels().get(1);
        MultiLevelManifest.Level roof = manifest.getLevels().get(2);
        assertEquals("tower_01", MultiLevelService.suggestedMapName(manifestFile, first));
        assertEquals("Tower Roof", MultiLevelService.suggestedMapName(manifestFile, roof));
        DmProject groundProject = service.loadLevel(manifestFile, ground.getId()).project();
        groundProject.getLighting().setTimeOfDayPreset("DUSK");
        service.saveLevel(manifestFile, ground.getId(), groundProject);

        MultiLevelService.ApplyResult result = service.apply(manifestFile, List.of(
                        item(new MultiLevelService.Existing(ground.getId()), "Ground"),
                        item(new MultiLevelService.Existing(roof.getId()), "Roof")),
                List.of(new MultiLevelService.Extraction(first.getId(), "tower_01")), null);

        Path extracted = root.resolve("tower_01").resolve("tower_01.dmmap");
        assertEquals(manifestFile, result.manifestFile());
        assertEquals(extracted, result.movedMaps().get(MultiLevelService.levelFile(manifestFile, first)));
        assertTrue(Files.isRegularFile(extracted));
        assertTrue(Files.isRegularFile(extracted.resolveSibling(
                projectService.load(extracted).getMap().getImagePath().replace('\\', '/'))));
        assertEquals("DUSK", projectService.load(extracted).getLighting().getTimeOfDayPreset());
        assertEquals(2, service.loadManifest(manifestFile).getLevels().size());
        assertEquals(2, library.scan().children().size());
    }

    @Test
    void dissolveSplitsEveryLevelIntoItsOwnMap() throws IOException {
        Path manifestFile = createTower().manifestFile();

        MultiLevelService.ApplyResult result = service.dissolve(manifestFile, null);

        assertNull(result.manifestFile());
        assertFalse(Files.exists(manifestFile.getParent()));
        assertTrue(Files.isRegularFile(root.resolve("tower_00").resolve("tower_00.dmmap")));
        assertTrue(Files.isRegularFile(root.resolve("tower_01").resolve("tower_01.dmmap")));
        assertEquals(2, result.movedMaps().size());
        assertEquals(2, library.scan().children().size());
    }

    @Test
    void mergingMultilevelMapsTakesTheLevelsOfTheOtherMap() throws IOException {
        Path tower = createTower().manifestFile();
        Path cave = service.create(root, "Cave", List.of(
                item(new MultiLevelService.Empty(), "Upper"),
                item(new MultiLevelService.Empty(), "Lower")), null).manifestFile();
        MultiLevelManifest towerManifest = service.loadManifest(tower);
        MultiLevelManifest caveManifest = service.loadManifest(cave);
        List<MultiLevelService.PlanItem> plan = new ArrayList<>(keepAll(towerManifest));
        for (MultiLevelManifest.Level level : caveManifest.getLevels()) {
            plan.add(item(new MultiLevelService.ForeignLevel(cave, level.getId()), level.getName()));
        }

        MultiLevelService.ApplyResult result = service.apply(tower, plan, null);

        assertEquals(tower, result.manifestFile());
        assertFalse(Files.exists(cave.getParent()));
        assertEquals(List.of("Ground", "First", "Upper", "Lower"),
                service.loadManifest(tower).getLevels().stream().map(MultiLevelManifest.Level::getName).toList());
        assertEquals(1, library.scan().children().size());
        Path lowerBefore = MultiLevelService.levelFile(cave, caveManifest.getLevels().get(1));
        MultiLevelService.LevelRef ref = service.locateLevel(result.movedMaps().get(lowerBefore));
        assertEquals(tower, ref.manifestFile());
    }

    @Test
    void takingAllButOneLevelCollapsesTheOtherMultilevelMap() throws IOException {
        Path tower = createTower().manifestFile();
        Path cave = service.create(root, "Cave", List.of(
                item(new MultiLevelService.Empty(), "Upper"),
                item(new MultiLevelService.Empty(), "Lower")), null).manifestFile();
        MultiLevelManifest.Level upper = service.loadManifest(cave).getLevels().get(0);
        List<MultiLevelService.PlanItem> plan = new ArrayList<>(keepAll(service.loadManifest(tower)));
        plan.add(item(new MultiLevelService.ForeignLevel(cave, upper.getId()), "Upper"));

        service.apply(tower, plan, null);

        assertFalse(Files.exists(cave));
        assertTrue(Files.isRegularFile(root.resolve("Cave").resolve("Cave.dmmap")));
        assertEquals(3, service.loadManifest(tower).getLevels().size());
    }

    @Test
    void dmZoomIsSharedBetweenLevels() throws IOException {
        Path manifestFile = createTower().manifestFile();
        MultiLevelManifest manifest = service.loadManifest(manifestFile);
        DmProject ground = service.loadLevel(manifestFile, manifest.getLevels().get(0).getId()).project();
        ground.getViews().getDmCamera().setZoom(2.5);
        service.saveLevel(manifestFile, manifest.getLevels().get(0).getId(), ground);

        DmProject first = service.loadLevel(manifestFile, manifest.getLevels().get(1).getId()).project();
        assertEquals(2.5, first.getViews().getDmCamera().getZoom(), 1e-9);
    }

    @Test
    void groupsFilesThatDifferOnlyByATrailingNumber() {
        Path dir = Path.of("maps");
        List<MultiLevelService.ImportGroup> groups = MultiLevelService.groupLevelFiles(List.of(
                dir.resolve("haus der sieben waagen_01.dd2vtt"),
                dir.resolve("Cave.dd2vtt"),
                dir.resolve("haus der sieben waagen_10.dd2vtt"),
                dir.resolve("Haus der sieben Waagen_00.dd2vtt"),
                dir.resolve("Inn 2.dd2vtt")));

        assertEquals(3, groups.size());
        assertEquals("haus der sieben waagen", groups.get(0).name());
        assertEquals(List.of("Haus der sieben Waagen_00.dd2vtt", "haus der sieben waagen_01.dd2vtt",
                        "haus der sieben waagen_10.dd2vtt"),
                groups.get(0).files().stream().map(file -> file.getFileName().toString()).toList());
        assertEquals(List.of("Level 00", "Level 01", "Level 10"), groups.get(0).levelNames());
        assertTrue(groups.get(0).multiLevel());
        assertEquals("Cave", groups.get(1).name());
        assertFalse(groups.get(1).multiLevel());
        assertEquals("Inn 2", groups.get(2).name());
        assertFalse(groups.get(2).multiLevel());
    }

    @Test
    void groupsFilesNumberedWithParenthesesFromRenamingAtOnce() {
        Path dir = Path.of("maps");
        List<MultiLevelService.ImportGroup> groups = MultiLevelService.groupLevelFiles(List.of(
                dir.resolve("kings castle (1).dd2vtt"),
                dir.resolve("kings castle (2).dd2vtt"),
                dir.resolve("kings castle (3).dd2vtt"),
                dir.resolve("Cave.dd2vtt")));

        assertEquals(2, groups.size());
        MultiLevelService.ImportGroup castle = groups.get(0);
        assertEquals("kings castle", castle.name());
        assertEquals(List.of("kings castle (1).dd2vtt", "kings castle (2).dd2vtt", "kings castle (3).dd2vtt"),
                castle.files().stream().map(file -> file.getFileName().toString()).toList());
        assertEquals(List.of("Level 1", "Level 2", "Level 3"), castle.levelNames());
        assertTrue(castle.multiLevel());
        assertFalse(groups.get(1).multiLevel());
    }

    @Test
    void shorterBaseNameStaysSeparateFromLongerNumberedPrefix() {
        Path dir = Path.of("maps");
        Path single = dir.resolve("schilftritt.dd2vtt");
        Path upper = dir.resolve("schilftritt_tor_01.dd2vtt");
        Path ground = dir.resolve("schilftritt_tor_00.dd2vtt");

        List<MultiLevelService.ImportGroup> groups = MultiLevelService.groupLevelFiles(List.of(single, upper, ground));

        assertEquals(2, groups.size());
        assertEquals(List.of(single), groups.get(0).files());
        assertFalse(groups.get(0).multiLevel());
        assertEquals(List.of(ground, upper), groups.get(1).files());
        assertEquals("schilftritt tor", groups.get(1).name());
        assertTrue(groups.get(1).multiLevel());
    }

    @Test
    void entireBaseNameJoinsMatchingNumberedPrefix() {
        Path dir = Path.of("maps");
        Path single = dir.resolve("schilftritt.dd2vtt");
        Path base = dir.resolve("schilftritt_tor.dd2vtt");
        Path ground = dir.resolve("schilftritt_tor_00.dd2vtt");
        Path upper = dir.resolve("schilftritt_tor_01.dd2vtt");

        List<MultiLevelService.ImportGroup> groups = MultiLevelService.groupLevelFiles(List.of(upper, single, base, ground));

        assertEquals(2, groups.size());
        assertEquals(List.of(base, ground, upper), groups.get(0).files());
        assertEquals(List.of("Base", "Level 00", "Level 01"), groups.get(0).levelNames());
        assertEquals(List.of(single), groups.get(1).files());
        assertFalse(groups.get(1).multiLevel());
    }

    @Test
    void singleMapJoinsLevelsWithItsEntireNameAsPrefix() {
        Path dir = Path.of("maps");
        Path base = dir.resolve("schilftritt.dd2vtt");
        Path ground = dir.resolve("schilftritt_00.dd2vtt");
        Path upper = dir.resolve("schilftritt_01.dd2vtt");

        List<MultiLevelService.ImportGroup> groups = MultiLevelService.groupLevelFiles(List.of(upper, base, ground));

        assertEquals(1, groups.size());
        assertEquals("schilftritt", groups.get(0).name());
        assertEquals(List.of(base, ground, upper), groups.get(0).files());
    }

    @Test
    void groupsLabelledLevelsAndTheirBaseFile() {
        Path dir = Path.of("maps");
        List<MultiLevelService.ImportGroup> groups = MultiLevelService.groupLevelFiles(List.of(
                dir.resolve("Gottloser Turm Upper Levels.dd2vtt"),
                dir.resolve("gottloser_turm_upper_levels_10.dd2vtt"),
                dir.resolve("gottloser_turm_upper_levels_02_barracks.dd2vtt"),
                dir.resolve("gottloser_turm_upper_levels_03_office.dd2vtt"),
                dir.resolve("Goblin Cave.dd2vtt"),
                dir.resolve("Goblin Camp.dd2vtt"),
                dir.resolve("Market 1 day.dd2vtt"),
                dir.resolve("Market 1 night.dd2vtt"),
                dir.resolve("other").resolve("Gottloser Turm Upper Levels.dd2vtt")));

        assertEquals(6, groups.size());
        MultiLevelService.ImportGroup tower = groups.get(0);
        assertEquals("Gottloser Turm Upper Levels", tower.name());
        assertEquals(List.of("Gottloser Turm Upper Levels.dd2vtt", "gottloser_turm_upper_levels_02_barracks.dd2vtt",
                        "gottloser_turm_upper_levels_03_office.dd2vtt", "gottloser_turm_upper_levels_10.dd2vtt"),
                tower.files().stream().map(file -> file.getFileName().toString()).toList());
        assertEquals(List.of("Level 01", "Level 02 – barracks", "Level 03 – office", "Level 10"), tower.levelNames());
        assertEquals("Goblin Cave", groups.get(1).name());
        assertEquals("Goblin Camp", groups.get(2).name());
        assertEquals("Market 1 day", groups.get(3).name());
        assertEquals("Market 1 night", groups.get(4).name());
        assertFalse(groups.get(5).multiLevel());
    }

    @Test
    void removingAllLevelsDeletesTheMap() throws IOException {
        Path manifestFile = createTower().manifestFile();

        MultiLevelService.ApplyResult result = service.apply(manifestFile, List.of(), null);

        assertNull(result.manifestFile());
        assertFalse(Files.exists(manifestFile.getParent()));
    }

    @Test
    void mergingLibraryMapsMovesThemIntoTheMultilevelMap() throws IOException {
        Path cellar = library.newMapFile(root, "Inn cellar");
        DmProject cellarProject = DmProject.builder().build();
        cellarProject.getLighting().setTimeOfDayPreset("DUSK");
        projectService.save(cellar, cellarProject);
        Files.createDirectories(cellar.getParent().resolve("assets"));
        Files.writeString(cellar.getParent().resolve("assets").resolve("tile.txt"), "asset");
        Path ground = library.newMapFile(root, "Inn ground floor");
        projectService.save(ground, DmProject.builder().build());

        MultiLevelService.ApplyResult result = service.create(root, "Inn", List.of(
                item(new MultiLevelService.LibraryMap(cellar.getParent(), cellar), "cellar"),
                item(new MultiLevelService.LibraryMap(ground.getParent(), ground), "ground floor")), null);

        assertFalse(Files.exists(cellar.getParent()));
        assertFalse(Files.exists(ground.getParent()));
        Path movedCellar = result.movedMaps().get(cellar.toAbsolutePath().normalize());
        assertTrue(Files.isRegularFile(movedCellar));
        assertEquals(MultiLevelService.LEVEL_FILE, movedCellar.getFileName().toString());
        assertTrue(Files.isRegularFile(movedCellar.getParent().resolve("assets").resolve("tile.txt")));
        // Shared settings start from the lowest level.
        assertEquals("DUSK", service.loadManifest(result.manifestFile()).getShared().getTimeOfDayPreset());
        assertEquals(1, library.scan().children().size());
    }

    @Test
    void unreadableLowestMapFailsTheMergeWithoutMovingAnything() throws IOException {
        Path broken = library.newMapFile(root, "Broken");
        Files.createDirectories(broken.getParent());
        Files.writeString(broken, "{ not json");
        Path ground = library.newMapFile(root, "Ground");
        projectService.save(ground, DmProject.builder().build());

        assertThrows(IOException.class, () -> service.create(root, "Inn", List.of(
                item(new MultiLevelService.LibraryMap(broken.getParent(), broken), "cellar"),
                item(new MultiLevelService.LibraryMap(ground.getParent(), ground), "ground")), null));

        assertTrue(Files.isRegularFile(broken));
        assertTrue(Files.isRegularFile(ground));
        assertFalse(Files.exists(root.resolve("Inn")));
    }

    @Test
    void failureAfterMovingMapsPutsThemBack() throws IOException {
        Path manifestFile = createTower().manifestFile();
        MultiLevelManifest before = service.loadManifest(manifestFile);
        Path attic = library.newMapFile(root, "Attic");
        projectService.save(attic, DmProject.builder().build());
        // Blocks writing the manifest, the last step of the change.
        Files.createDirectories(manifestFile.resolveSibling(manifestFile.getFileName() + ".tmp").resolve("x"));

        List<MultiLevelService.PlanItem> plan = new java.util.ArrayList<>(keepAll(before));
        plan.add(item(new MultiLevelService.LibraryMap(attic.getParent(), attic), "attic"));
        assertThrows(IOException.class, () -> service.apply(manifestFile, plan, null));

        assertTrue(Files.isRegularFile(attic));
        MultiLevelManifest after = service.loadManifest(manifestFile);
        assertEquals(before.getLevels().size(), after.getLevels().size());
        try (var dirs = Files.list(manifestFile.resolveSibling(MultiLevelService.LEVELS_DIR))) {
            assertEquals(before.getLevels().size(), dirs.count());
        }
    }

    @Test
    void multilevelMapsCannotBeMergedIntoAnotherOne() throws IOException {
        Path tower = createTower().manifestFile();
        assertThrows(IOException.class, () -> service.create(root, "Castle", List.of(
                item(new MultiLevelService.Empty(), "Hall"),
                item(new MultiLevelService.LibraryMap(tower.getParent(), tower), "Tower")), null));
        assertTrue(Files.exists(tower));
        assertFalse(Files.exists(root.resolve("Castle")));
    }

    @Test
    void aNewMultilevelMapNeedsTwoLevels() {
        assertThrows(IOException.class, () -> service.create(root, "Castle",
                List.of(item(new MultiLevelService.Empty(), "Hall")), null));
        assertFalse(Files.exists(root.resolve("Castle")));
    }

    @Test
    void libraryRenameCopyAndMoveKeepTheMultilevelPackageIntact() throws IOException {
        Path manifestFile = createTower().manifestFile();
        MultiLevelManifest.Level level = service.loadManifest(manifestFile).getLevels().get(1);
        Path levelFile = MultiLevelService.levelFile(manifestFile, level);

        MapLibraryService.Entry entry = library.scan().children().get(0);
        MapLibraryService.Result renamed = library.rename(entry, "Keep");
        Path renamedManifest = root.resolve("Keep").resolve("Keep.dmlevels");
        assertEquals(renamedManifest, renamed.movedMaps().get(manifestFile));
        assertEquals(MultiLevelService.levelFile(renamedManifest, level), renamed.movedMaps().get(levelFile));
        assertTrue(Files.isRegularFile(renamedManifest));

        MapLibraryService.Entry keep = library.scan().children().get(0);
        Path copy = library.copy(keep).createdMap();
        assertEquals(root.resolve("Keep (Copy)").resolve("Keep (Copy).dmlevels"), copy);
        assertEquals(2, service.loadManifest(copy).getLevels().size());

        Path folder = library.createFolder(root, "Buildings");
        MapLibraryService.Entry toMove = library.scan().children().stream()
                .filter(e -> e.name().equals("Keep")).findFirst().orElseThrow();
        MapLibraryService.Result movedResult = library.move(toMove, folder);
        Path movedManifest = folder.resolve("Keep").resolve("Keep.dmlevels");
        assertEquals(movedManifest, movedResult.movedMaps().get(renamedManifest));
        assertTrue(Files.isRegularFile(MultiLevelService.levelFile(movedManifest, level)));
    }

    @Test
    void thumbnailShowsTheLastOpenedLevel() throws IOException {
        Path manifestFile = createTower().manifestFile();
        byte[] initial = library.loadOrCreateThumbnail(manifestFile);
        assertNotNull(initial);
        BufferedImage lowest = ImageIO.read(new java.io.ByteArrayInputStream(initial));
        assertTrue(lowest.getWidth() > lowest.getHeight(), "lowest level is 40x20");

        MultiLevelManifest.Level first = service.loadManifest(manifestFile).getLevels().get(1);
        service.saveLevel(manifestFile, first.getId(), service.loadLevel(manifestFile, first.getId()).project());

        BufferedImage current = ImageIO.read(new java.io.ByteArrayInputStream(library.loadOrCreateThumbnail(manifestFile)));
        assertEquals(current.getWidth(), current.getHeight(), "first level is 30x30");
    }

    @Test
    void naturalOrderComparesNumbersByValue() {
        List<String> names = new ArrayList<>(List.of("tower_10", "tower_2", "Tower_1", "tower"));
        names.sort(MultiLevelService.NATURAL_ORDER);
        assertEquals(List.of("tower", "Tower_1", "tower_2", "tower_10"), names);
    }

    @Test
    void suggestedNamesDropTheSharedPart() {
        List<String> house = List.of("haus der sieben waagen_00", "haus der sieben waagen_01");
        assertEquals("haus der sieben waagen", MultiLevelService.commonName(house));
        assertEquals(List.of("Level 00", "Level 01"), MultiLevelService.defaultLevelNames(house));

        List<String> tower = List.of("gottloser turm", "gottloser_turm_upper_levels_02_barracks",
                "gottloser_turm_upper_levels_10");
        assertEquals("gottloser turm", MultiLevelService.commonName(tower));
        assertEquals(List.of("Level 1", "upper levels 02 barracks", "upper levels 10"),
                MultiLevelService.defaultLevelNames(tower));

        assertEquals("Cave", MultiLevelService.commonName(List.of("Cave", "Tavern")));
        assertEquals(List.of("Cave", "Tavern"), MultiLevelService.defaultLevelNames(List.of("Cave", "Tavern")));
        assertEquals(List.of("Tavern"), MultiLevelService.defaultLevelNames(List.of("Tavern")));
    }
}
