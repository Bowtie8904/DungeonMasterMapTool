package dmmt.ui;

import dmmt.testkit.Fx;
import dmmt.online.Campaign;
import dmmt.online.OnlineSessionController;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import javafx.scene.input.KeyCode;

class PartyDockTest {
    @TempDir Path temp;

    @BeforeAll
    static void startFx() throws Exception {
        Fx.start();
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
        task.get(30, TimeUnit.SECONDS);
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
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void stripShowsPortraitsAndNumberShortcutsActivateListedActors() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Campaign campaign = Campaign.builder().name("Test").actors(List.of(
                    Campaign.Actor.builder().id("a").name("Aster").build(),
                    Campaign.Actor.builder().id("b").name("Bramble").build())).build();
            AtomicInteger located = new AtomicInteger();
            OnlinePlayPanel.Actions actions = new OnlinePlayPanel.Actions() {
                @Override public void placeActor(Campaign c, Campaign.Actor actor) { }
                @Override public void openSheet(Campaign c, Campaign.Actor actor) { }
                @Override public int foreignActorTokens(Campaign c) { return 0; }
                @Override public void removeForeignActorTokens(Campaign c) { }
                @Override public void locateOrPlaceActor(Campaign c, Campaign.Actor actor) {
                    located.set(actor.getName().equals("Aster") ? 1 : 2);
                }
            };
            PartyDock dock = new PartyDock(new OnlineSessionController(temp, null), actions, () -> campaign, () -> { });

            assertEquals(1, PartyDock.shortcutNumber(KeyCode.DIGIT1));
            assertEquals(9, PartyDock.shortcutNumber(KeyCode.NUMPAD9));
            assertEquals(0, PartyDock.shortcutNumber(KeyCode.A));
            assertTrue(dock.activateNumberShortcut(1));
            assertEquals(1, located.get());

            assertEquals(2, dock.portraitCount());
            assertEquals("2", dock.countText());
            assertFalse(dock.activateNumberShortcut(3));
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void panelOpensClosesAndStaysOpenWhenPinned() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Campaign campaign = Campaign.builder().name("Test").actors(List.of(
                    Campaign.Actor.builder().id("a").name("Aster").build())).build();
            PartyDock dock = new PartyDock(new OnlineSessionController(temp, null), actions(), () -> campaign, () -> { });

            assertFalse(dock.openProperty().get());
            dock.openToggle().fire();
            assertTrue(dock.openProperty().get());
            dock.closeUnlessPinned();
            assertFalse(dock.openProperty().get(), "A map click closes the unpinned panel");

            dock.toggleOpen();
            dock.pinnedProperty().set(true);
            dock.closeUnlessPinned();
            assertTrue(dock.openProperty().get(), "A pinned panel stays open on a map click");
            assertTrue(dock.close(), "Esc closes even a pinned panel");
            assertFalse(dock.openProperty().get());
            assertFalse(dock.close());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void listsAndLocatesAdversariesOnTheCurrentMapWithoutACampaign() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            AtomicReference<String> located = new AtomicReference<>();
            OnlinePlayPanel.Actions actions = new OnlinePlayPanel.Actions() {
                @Override public void placeActor(Campaign c, Campaign.Actor actor) { }
                @Override public void openSheet(Campaign c, Campaign.Actor actor) { }
                @Override public int foreignActorTokens(Campaign c) { return 0; }
                @Override public void removeForeignActorTokens(Campaign c) { }
                @Override public List<OnlinePlayPanel.MapAdversary> mapAdversaries() {
                    return List.of(new OnlinePlayPanel.MapAdversary("token-1", "Goblin", 2, 5, false));
                }
                @Override public void locateToken(String tokenId) { located.set(tokenId); }
            };
            PartyDock dock = new PartyDock(new OnlineSessionController(temp, null), actions, () -> null, () -> { });

            assertTrue(dock.hasMapAdversaries());
            assertEquals(1, dock.mapAdversaryCount());
            assertTrue(dock.adversaryButton().isVisible());
            dock.adversaryButton().fire();
            assertTrue(dock.showsAdversaryPage(), "The strip's adversary button opens the panel on that tab");
            dock.mapAdversaryButton(0).fire();
            assertEquals("token-1", located.get());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void partyInventoryRowIsHiddenUntilTheCampaignIsHostedAndOpensThroughTheActions() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Campaign campaign = Campaign.builder().name("Test").system("daggerheart").actors(List.of(
                    Campaign.Actor.builder().id("a").name("Aster").build())).build();
            AtomicReference<Campaign> opened = new AtomicReference<>();
            OnlinePlayPanel.Actions actions = new OnlinePlayPanel.Actions() {
                @Override public void placeActor(Campaign c, Campaign.Actor actor) { }
                @Override public void openSheet(Campaign c, Campaign.Actor actor) { }
                @Override public int foreignActorTokens(Campaign c) { return 0; }
                @Override public void removeForeignActorTokens(Campaign c) { }
                @Override public void openPartyInventory(Campaign c) { opened.set(c); }
            };
            PartyDock dock = new PartyDock(new OnlineSessionController(temp, null), actions, () -> campaign, () -> { });
            dock.refresh();
            assertFalse(dock.partyInventory.isVisible(), "not hosting: no party inventory row");
            assertFalse(dock.partyInventory.isManaged());
            assertEquals(List.of("Aster"), dock.listedActorNames(), "the party is no actor of the tree");
            dock.partyInventory.fire();
            assertSame(campaign, opened.get());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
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
