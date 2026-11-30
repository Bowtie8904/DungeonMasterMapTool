package dmmt.ui;

import dmmt.FxTestSupport;
import dmmt.online.Campaign;
import dmmt.online.OnlineSessionController;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PartyDockTest {
    @TempDir Path temp;

    @BeforeAll
    static void startFx() throws Exception {
        FxTestSupport.startJavaFx();
    }

    @Test
    void hidesDisabledActorsAndTheirFoldersUntilToggled() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Campaign campaign = Campaign.builder().name("Test")
                    .actors(List.of(
                            Campaign.Actor.builder().id("enabled").name("Enabled hero").build(),
                            Campaign.Actor.builder().id("disabled").name("Disabled hero")
                                    .disabled(true).folder("Only Disabled").build()))
                    .actorFolders(List.of("Only Disabled"))
                    .build();
            PartyDock dock = new PartyDock(new OnlineSessionController(temp, null), actions(), () -> campaign, () -> { });

            assertEquals(List.of("Enabled hero"), dock.listedActorNames());
            assertEquals(List.of(), dock.listedFolderPaths());
            assertEquals("1", dock.hiddenCountText());

            dock.showDisabledToggle().fire();

            assertEquals(List.of("Disabled hero", "Enabled hero"), dock.listedActorNames());
            assertEquals(List.of("Only Disabled"), dock.listedFolderPaths());
            assertEquals("", dock.hiddenCountText());
            return null;
        });
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    @Test
    void explainsWhenEveryActorIsDisabled() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Campaign campaign = Campaign.builder().name("Test").actors(List.of(
                    Campaign.Actor.builder().id("disabled").name("Disabled hero").disabled(true).build())).build();
            PartyDock dock = new PartyDock(new OnlineSessionController(temp, null), actions(), () -> campaign, () -> { });

            assertTrue(dock.listedActorNames().isEmpty());
            assertEquals("Your only actor is disabled.", dock.emptyMessage());
            dock.showDisabledToggle().fire();
            assertEquals(List.of("Disabled hero"), dock.listedActorNames());
            return null;
        });
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    private static OnlinePlayPanel.Actions actions() {
        return new OnlinePlayPanel.Actions() {
            @Override public void placeActor(Campaign campaign, Campaign.Actor actor) { }
            @Override public void openSheet(Campaign campaign, Campaign.Actor actor) { }
            @Override public int foreignActorTokens(Campaign campaign) { return 0; }
            @Override public void removeForeignActorTokens(Campaign campaign) { }
        };
    }
}
