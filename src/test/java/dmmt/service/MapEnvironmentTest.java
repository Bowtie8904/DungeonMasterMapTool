package dmmt.service;

import dmmt.model.DaggerheartAdversary;
import dmmt.model.DaggerheartEnvironment;
import dmmt.model.DmProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The environment of a map: stored in the map like a placed adversary, shared by the levels of a multilevel map. */
class MapEnvironmentTest {
    @TempDir Path temp;

    private static DmProject.TokenDefinition entry(String name, int difficulty) {
        return DmProject.TokenDefinition.builder().id("env-1").name(name).shape(DmProject.TokenShape.SQUARE)
                .environment(DaggerheartEnvironment.builder().name(name).tier(2).difficulty(difficulty)
                        .features(List.of(DaggerheartAdversary.Feature.builder().name("Test Drip")
                                .classification("Passive").description("Drip.").build())).build())
                .build();
    }

    @Test
    void theMapKeepsItsOwnCopyThatSurvivesSavingAndOpeningWithoutTheLibrary() throws Exception {
        DmProject project = new DmProject();
        project.setEnvironment(TokenLibraryService.environmentOf(entry("Test Grotto", 12)));
        project.getEnvironment().setTokens(3);
        Path file = temp.resolve("map.dmmap");
        new ProjectService().save(file, project);

        DmProject loaded = new ProjectService().load(file);
        assertEquals("env-1", loaded.getEnvironment().getLibraryId());
        assertEquals("Test Grotto", loaded.getEnvironment().getName());
        assertEquals(12, loaded.getEnvironment().getStatblock().getDifficulty());
        assertEquals("Test Drip", loaded.getEnvironment().getStatblock().getFeatures().getFirst().getName());
        assertEquals(3, loaded.getEnvironment().getTokens());

        DmProject none = new DmProject();
        new ProjectService().save(temp.resolve("plain.dmmap"), none);
        assertNull(new ProjectService().load(temp.resolve("plain.dmmap")).getEnvironment());
    }

    @Test
    void libraryEditsRefreshTheCopyButKeepItsTokens() throws Exception {
        var library = new TokenLibraryService(temp.resolve("tokens"));
        library.put(entry("Renamed Grotto", 15), "");
        DmProject project = new DmProject();
        project.setEnvironment(TokenLibraryService.environmentOf(entry("Test Grotto", 12)));
        project.getEnvironment().setTokens(2);
        library.resolve(project);
        assertEquals("Renamed Grotto", project.getEnvironment().getName());
        assertEquals(15, project.getEnvironment().getStatblock().getDifficulty());
        assertEquals(2, project.getEnvironment().getTokens());
        assertFalse(TokenLibraryService.refreshEnvironment(project.getEnvironment(), entry("Renamed Grotto", 15)));

        library.delete("env-1");
        library.resolve(project);
        assertEquals("Renamed Grotto", project.getEnvironment().getName(), "A deleted entry leaves the map's copy alone");
    }

    @Test
    void allLevelsOfAMultilevelMapShareTheEnvironment() {
        DmProject level = new DmProject();
        level.setEnvironment(TokenLibraryService.environmentOf(entry("Test Grotto", 12)));
        level.getEnvironment().setTokens(1);
        var shared = MultiLevelService.captureShared(level);
        level.getEnvironment().setTokens(5);
        assertEquals(1, shared.getEnvironment().getTokens(), "The shared settings hold a copy");

        DmProject other = new DmProject();
        new MultiLevelService(null, new ProjectService(), null).applyShared(shared, other);
        assertEquals("Test Grotto", other.getEnvironment().getName());
        assertEquals(1, other.getEnvironment().getTokens());
        assertNotSame(shared.getEnvironment(), other.getEnvironment());

        var cleared = MultiLevelService.captureShared(new DmProject());
        new MultiLevelService(null, new ProjectService(), null).applyShared(cleared, other);
        assertNull(other.getEnvironment(), "Removing it on one level removes it on all");
    }
}
