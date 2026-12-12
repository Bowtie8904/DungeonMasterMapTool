package dmmt.service;

import dmmt.model.DmProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DaggerheartEnvironmentClipboardTest {
    private final DaggerheartEnvironmentClipboard clipboard = new DaggerheartEnvironmentClipboard();

    @Test
    void parsesEnvironmentDataAndIgnoresExportedState() {
        var imported = clipboard.parse("""
                {"format":"daggerheart-companion/environment","version":1,"system":"daggerheart",
                 "environment":{"sourceId":"7","name":"Test Grotto","tier":3,"category":"Exploration",
                  "description":"A test cave.","impulses":"Echo, drip","difficulty":16,
                  "potentialAdversaries":"Bats ([Test Bat](http://localhost:9980/?adversary=Test%20Bat)), rivals",
                  "features":[{"name":"Test Drip","classification":"Passive","description":"Countdown (6)."},
                              {"name":"Test Fall","classification":"Action","description":"Take 3d10+3 physical damage."}]},
                 "token":{"name":"Test Grotto","color":null,"imageUrl":"http://localhost:9980/grotto.png"},
                 "state":{"tokens":4,"note":"ignored"}}
                """);

        var environment = imported.environment();
        assertEquals("Test Grotto", environment.getName());
        assertEquals("7", environment.getSourceId());
        assertEquals(3, environment.getTier());
        assertEquals("Exploration", environment.getCategory());
        assertEquals(16, environment.getDifficulty());
        assertEquals("Echo, drip", environment.getImpulses());
        assertTrue(environment.getPotentialAdversaries().contains("[Test Bat]"));
        assertEquals(2, environment.getFeatures().size());
        assertEquals("Passive", environment.getFeatures().getFirst().getClassification());
        assertEquals("http://localhost:9980/grotto.png", imported.imageUrl());

        DmProject.TokenDefinition definition = imported.tokenDefinition();
        assertEquals("Test Grotto", definition.getName());
        assertEquals(DmProject.TokenShape.SQUARE, definition.getShape());
        assertNull(definition.getAdversary());
        assertSame(environment, definition.getEnvironment());
        assertEquals(TokenLibraryService.Section.ENVIRONMENTS, TokenLibraryService.Section.of(definition));
    }

    @Test
    void entryNameFallsBackToTheEnvironmentName() {
        var imported = clipboard.parse("""
                {"format":"daggerheart-companion/environment","version":1,"system":"daggerheart",
                 "environment":{"name":"Test Plain","tier":1,"difficulty":10}}
                """);
        assertEquals("Test Plain", imported.name());
        assertNull(imported.imageUrl());
        assertTrue(imported.environment().getFeatures().isEmpty());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "{}",
            "not json",
            """
            {"format":"daggerheart-companion/adversary","version":1,"system":"daggerheart",
             "environment":{"name":"Wrong format","tier":1,"difficulty":10}}""",
            """
            {"format":"daggerheart-companion/environment","version":2,"system":"daggerheart",
             "environment":{"name":"Wrong version","tier":1,"difficulty":10}}""",
            """
            {"format":"daggerheart-companion/environment","version":1,"system":"daggerheart",
             "environment":{"name":" ","tier":1,"difficulty":10}}""",
            """
            {"format":"daggerheart-companion/environment","version":1,"system":"daggerheart",
             "environment":{"name":"Bad tier","tier":5,"difficulty":10}}""",
            """
            {"format":"daggerheart-companion/environment","version":1,"system":"daggerheart",
             "environment":{"name":"Bad features","tier":1,"difficulty":10,"features":{}}}""",
            """
            {"format":"daggerheart-companion/environment","version":1,"system":"daggerheart",
             "environment":{"name":"Bad text","tier":1,"difficulty":10,"impulses":7}}"""})
    void rejectsUnsupportedOrInvalidExports(String json) {
        assertThrows(IllegalArgumentException.class, () -> clipboard.parse(json));
    }

    @Test
    void environmentsLiveInTheirOwnFolderTreeAndSurviveReload(@org.junit.jupiter.api.io.TempDir Path temp)
            throws Exception {
        var service = new TokenLibraryService(temp);
        service.createFolder(TokenLibraryService.Section.ENVIRONMENTS, "", "Caves");
        var definition = clipboard.parse("""
                {"format":"daggerheart-companion/environment","version":1,"system":"daggerheart",
                 "environment":{"name":"Test Grotto","tier":2,"difficulty":12,
                  "features":[{"name":"Test Drip","classification":"Passive","description":"Drip."}]}}
                """).tokenDefinition();
        service.put(definition, "Caves");
        assertThrows(java.io.IOException.class, () -> service.put(TokenLibraryService.duplicate(
                DmProject.TokenDefinition.builder().id("img").name("Image").build()), "Caves"),
                "Images cannot use an Environments folder");

        var library = new TokenLibraryService(temp).load();
        assertEquals(java.util.List.of("Caves"), library.getEnvironmentFolders());
        assertTrue(library.getFolders().isEmpty());
        assertTrue(library.getAdversaryFolders().isEmpty());
        var entry = library.getEntries().getFirst();
        assertEquals(TokenLibraryService.Section.ENVIRONMENTS, entry.section());
        assertEquals("Test Drip", entry.getToken().getEnvironment().getFeatures().getFirst().getName());

        var renamed = TokenLibraryService.copy(entry.getToken());
        renamed.setName("Renamed Grotto");
        service.put(renamed, "Caves");
        assertEquals("Renamed Grotto",
                service.load().getEntries().getFirst().getToken().getEnvironment().getName(),
                "The entry name leads, like for adversaries");
        service.deleteFolder(TokenLibraryService.Section.ENVIRONMENTS, "Caves");
        assertTrue(service.load().getEntries().isEmpty());
    }
}
