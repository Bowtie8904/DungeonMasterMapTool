package dmmt.app;

import dmmt.model.DmProject;
import dmmt.online.AdversaryDamageRoll;
import dmmt.service.MultiLevelService;
import dmmt.service.TokenLibraryService;
import dmmt.ui.AdversaryStatblockWindow;
import dmmt.ui.EnvironmentOverlay;
import dmmt.ui.EnvironmentStatblock;
import dmmt.ui.EnvironmentStatblockWindow;
import dmmt.ui.TokenBrowser;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Encounter tab's statblocks outside the library: statblock windows of library adversaries and environments, and the
 * environment of the open map (stored in the map like a placed adversary, DM only) with its map overlay. Runs on the
 * JavaFX application thread.
 */
final class EncounterController {
    /** Settings id that hides the map environment pill (hiding the Encounter section hides it too). */
    static final String HIDDEN_CONTROL = "encounter.mapEnvironment";

    private final DungeonMasterMapToolApplication app;
    private final StatblockActions actions;
    private final Map<String, AdversaryStatblockWindow> adversaryWindows = new HashMap<>();
    private final Map<String, EnvironmentStatblockWindow> environmentWindows = new HashMap<>();
    /** Window key of the statblock of a map's copy whose library entry is gone. */
    private static final String MAP_COPY = "map-copy";
    EnvironmentOverlay overlay;
    /** What {@link #update} showed last, so unrelated session changes redraw nothing. */
    private String lastShown;

    EncounterController(DungeonMasterMapToolApplication app) {
        this.app = app;
        this.actions = new StatblockActions(() -> app.onlineController, () -> app.primaryStage,
                app.onlinePlay::adversaryRollsSecret, app::status);
    }

    /** What the Encounter tab's statblock entries do. */
    TokenBrowser.Hooks browserHooks() {
        return new TokenBrowser.Hooks() {
            @Override
            public void openStatblock(DmProject.TokenDefinition token) {
                EncounterController.this.openStatblock(token);
            }

            @Override
            public void activateEnvironment(DmProject.TokenDefinition environment) {
                choose(environment.getId());
            }

            @Override
            public String activeEnvironmentId() {
                DmProject.MapEnvironment current = current();
                return current == null ? null : current.getLibraryId();
            }

            @Override
            public void libraryChanged() {
                refreshFromLibrary();
                refreshWindows();
                lastShown = null;
                update();
            }
        };
    }

    /** The overlay of the shown map's environment, placed next to the level switcher. */
    EnvironmentOverlay createOverlay() {
        overlay = new EnvironmentOverlay(new EnvironmentOverlay.Host() {
            @Override
            public List<DmProject.TokenDefinition> environments() {
                return library().stream().filter(token -> token.getEnvironment() != null).toList();
            }

            @Override
            public void choose(String environmentId) {
                EncounterController.this.choose(environmentId);
            }

            @Override
            public void openFull(DmProject.TokenDefinition environment) {
                if (find(environment.getId()) != null) openStatblock(environment);
                else openMapCopy();
            }

            @Override
            public EnvironmentStatblock.Actions actions(DmProject.TokenDefinition environment) {
                return environmentActions(environment.getId());
            }
        });
        return overlay;
    }

    /** Shows the open map's environment; called when the map, the library or the session changes. */
    void update() {
        if (overlay == null) return;
        boolean visible = app.state.getProject() != null && !app.preferences.hiddenControls().contains(HIDDEN_CONTROL)
                && !app.preferences.hiddenSections().contains("encounter");
        DmProject.MapEnvironment current = visible ? current() : null;
        // Called on every session change (chat, rolls); only a different environment or token count redraws.
        String shown = visible + "|" + current;
        if (shown.equals(lastShown)) return;
        lastShown = shown;
        overlay.show(current == null ? null : definition(current), visible);
        if (app.encounterBrowser != null) app.encounterBrowser.refreshRows();
        environmentWindows.values().stream().filter(EnvironmentStatblockWindow::isShowing).toList()
                .forEach(EnvironmentStatblockWindow::refresh);
    }

    /** A library environment dropped on the map becomes the map's environment. */
    void dropped(DmProject.TokenDefinition environment) {
        choose(environment.getId());
    }

    private DmProject.MapEnvironment current() {
        DmProject project = app.state.getProject();
        return project == null ? null : project.getEnvironment();
    }

    /** The map's copy as a library-like entry, for the overlay and the statblock window. */
    private static DmProject.TokenDefinition definition(DmProject.MapEnvironment environment) {
        return DmProject.TokenDefinition.builder().id(environment.getLibraryId()).name(environment.getName())
                .environment(environment.getStatblock()).build();
    }

    /** Makes library entry {@code environmentId} the open map's environment (null removes it), as one undo step. */
    private void choose(String environmentId) {
        DmProject project = app.state.getProject();
        if (project == null) {
            app.status("Open a map first.");
            return;
        }
        DmProject.TokenDefinition chosen = environmentId == null ? null : find(environmentId);
        if (environmentId != null && (chosen == null || chosen.getEnvironment() == null)) {
            app.status("The environment no longer exists in the library.");
            return;
        }
        DmProject.MapEnvironment before = MultiLevelService.copyEnvironment(project.getEnvironment());
        DmProject.MapEnvironment after = chosen == null ? null : TokenLibraryService.environmentOf(chosen);
        if (before == null && after == null) return;
        String label = after == null ? "Remove map environment" : "Set map environment";
        app.editorHistory.execute(label, () -> setEnvironment(after), () -> setEnvironment(before));
        app.status(after == null ? "The map has no environment now." : after.getName() + " is the map's environment now.");
    }

    private void changeTokens(int delta) {
        DmProject.MapEnvironment current = current();
        if (current == null) return;
        int next = Math.clamp(current.getTokens() + (long) delta, 0, DmProject.MapEnvironment.MAX_TOKENS);
        if (next == current.getTokens()) return;
        DmProject.MapEnvironment before = MultiLevelService.copyEnvironment(current);
        DmProject.MapEnvironment after = MultiLevelService.copyEnvironment(current);
        after.setTokens(next);
        app.editorHistory.execute(delta > 0 ? "Add environment token" : "Remove environment token",
                () -> setEnvironment(after), () -> setEnvironment(before));
    }

    /** Applies an environment state (also on undo and redo); the copies are never shared with the history. */
    private void setEnvironment(DmProject.MapEnvironment environment) {
        DmProject project = app.state.getProject();
        if (project == null) return;
        project.setEnvironment(MultiLevelService.copyEnvironment(environment));
        update();
    }

    /** Library edits (rename, re-import) reach the open map's copy while its entry exists, like image tokens. */
    private void refreshFromLibrary() {
        DmProject.MapEnvironment current = current();
        DmProject.TokenDefinition entry = current == null ? null : find(current.getLibraryId());
        if (entry != null && entry.getEnvironment() != null && TokenLibraryService.refreshEnvironment(current, entry)) {
            app.editorHistory.bumpVersion();
        }
    }

    /** The full statblock of the map's copy, for a map whose environment is not in this library. */
    private void openMapCopy() {
        EnvironmentStatblockWindow existing = environmentWindows.get(MAP_COPY);
        if (existing != null && existing.isShowing()) {
            existing.refresh();
            existing.focus();
            return;
        }
        DmProject.MapEnvironment current = current();
        if (current == null) return;
        String id = current.getLibraryId();
        environmentWindows.put(MAP_COPY, new EnvironmentStatblockWindow(app.primaryStage, () -> {
            DmProject.MapEnvironment shown = current();
            return shown == null || !java.util.Objects.equals(shown.getLibraryId(), id) ? null : definition(shown);
        }, environmentActions(id), false));
    }

    private void openStatblock(DmProject.TokenDefinition token) {
        String id = token.getId();
        if (token.getEnvironment() != null) {
            EnvironmentStatblockWindow existing = environmentWindows.get(id);
            if (existing != null && existing.isShowing()) {
                existing.refresh();
                existing.focus();
                return;
            }
            environmentWindows.put(id, new EnvironmentStatblockWindow(app.primaryStage, () -> find(id),
                    environmentActions(id), true));
        } else if (token.getAdversary() != null) {
            AdversaryStatblockWindow existing = adversaryWindows.get(id);
            if (existing != null && existing.isShowing()) {
                existing.refresh();
                existing.focus();
                return;
            }
            adversaryWindows.put(id, AdversaryStatblockWindow.library(app.primaryStage, () -> find(id),
                    (label, expression, attack, experiences, damage) -> {
                        DmProject.TokenDefinition current = find(id);
                        actions.roll(label, expression, attack, experiences, damage == null || current == null ? null
                                : new AdversaryDamageRoll(TokenLibraryService.adversaryName(current), damage.name(),
                                AdversaryDamageRoll.damageTypeOf(label), damage.text()));
                    },
                    (label, trait) -> {
                        DmProject.TokenDefinition current = find(id);
                        actions.reaction(trait, current == null || current.getAdversary() == null ? null
                                : current.getAdversary().getDifficulty());
                    },
                    actions::linkFeature, actions::countdown));
        }
    }

    /** The statblock actions of library environment {@code id}, wherever its statblock is shown. */
    private EnvironmentStatblock.Actions environmentActions(String id) {
        return new EnvironmentStatblock.Actions() {
            @Override
            public void roll(String label, String expression, AdversaryStatblockWindow.DamageSource damage) {
                DmProject.TokenDefinition current = entry(id);
                actions.roll(label, expression, false, List.of(), damage == null || current == null ? null
                        : new AdversaryDamageRoll(TokenLibraryService.adversaryName(current), damage.name(),
                        AdversaryDamageRoll.damageTypeOf(label), damage.text()));
            }

            @Override
            public void reaction(String trait) {
                DmProject.TokenDefinition current = entry(id);
                actions.reaction(trait, current == null || current.getEnvironment() == null ? null
                        : current.getEnvironment().getDifficulty());
            }

            @Override
            public void linkFeature(String name, String classification, String text) {
                DmProject.TokenDefinition current = entry(id);
                actions.linkFeature(current == null ? null : TokenLibraryService.adversaryName(current), name,
                        classification, text);
            }

            @Override
            public void countdown(String name, int value) {
                actions.countdown(name, value);
            }

            @Override
            public boolean tracksTokens() {
                DmProject.MapEnvironment current = current();
                return current != null && java.util.Objects.equals(current.getLibraryId(), id);
            }

            @Override
            public int tokens() {
                DmProject.MapEnvironment current = current();
                return current == null ? 0 : current.getTokens();
            }

            @Override
            public void changeTokens(int delta) {
                EncounterController.this.changeTokens(delta);
            }

            @Override
            public boolean knowsAdversary(String name) {
                return app.encounterBrowser != null && app.encounterBrowser.findAdversary(name) != null;
            }

            @Override
            public void openAdversary(String name) {
                DmProject.TokenDefinition adversary = app.encounterBrowser == null ? null
                        : app.encounterBrowser.findAdversary(name);
                if (adversary != null) openStatblock(adversary);
            }
        };
    }

    private void refreshWindows() {
        adversaryWindows.values().stream().filter(AdversaryStatblockWindow::isShowing).toList()
                .forEach(AdversaryStatblockWindow::refresh);
        environmentWindows.values().stream().filter(EnvironmentStatblockWindow::isShowing).toList()
                .forEach(EnvironmentStatblockWindow::refresh);
    }

    /** The library entry {@code id}, else the open map's copy when it came from that entry, else null. */
    private DmProject.TokenDefinition entry(String id) {
        DmProject.TokenDefinition library = find(id);
        if (library != null) return library;
        DmProject.MapEnvironment current = current();
        return current != null && java.util.Objects.equals(current.getLibraryId(), id) ? definition(current) : null;
    }

    /** A copy of the library entry {@code id}, or null when it is gone (or the host library is not loaded yet). */
    private DmProject.TokenDefinition find(String id) {
        return id == null || app.encounterBrowser == null ? null : app.encounterBrowser.resolveDefinition(id);
    }

    private List<DmProject.TokenDefinition> library() {
        return app.encounterBrowser == null ? List.of() : app.encounterBrowser.entries();
    }
}
