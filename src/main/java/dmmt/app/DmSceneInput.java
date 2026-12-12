package dmmt.app;

import dmmt.app.editor.EditorTool;
import dmmt.model.Tuning;
import dmmt.ui.PartyDock;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;

/**
 * Scene-wide input of the DM window: the keyboard shortcuts (save, undo and redo, copy and paste, levels, ping, laser,
 * party, audio, pausing online play, deleting the selection) and the click filter that ends a nudge and closes the
 * light menu. Shortcuts stay out of the way while text is typed or embedded browser content has the focus.
 * <p>Runs on the JavaFX application thread.
 */
final class DmSceneInput {
    private final DungeonMasterMapToolApplication app;

    DmSceneInput(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    void install(Scene scene) {
        // Clicks inside the popup never reach this scene, so any click here is "outside" the menu.
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            app.groupSelection.finishNudge();
            app.editing.contextMenu().hide();
        });
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> toggleOnlinePause(scene, event));
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> activatePartyMember(scene, event));
        scene.setOnKeyPressed(event -> onKeyPressed(scene, event));
    }

    /** Typing goes to embedded browser content (compendium, sheets, chat): map shortcuts must not react. */
    boolean embeddedContentHasFocus(Scene scene) {
        return app.compendiumWindow.containsFocus() || app.onlinePlay.characterSheetHasFocus()
                || app.chatView != null && app.chatView.containsFocus(scene);
    }

    /** The configured pause key pauses or resumes online play while hosting. */
    private void toggleOnlinePause(Scene scene, KeyEvent event) {
        if (embeddedContentHasFocus(scene)) return;
        if (app.onlineController == null || !app.onlineController.running()) return;
        KeyCode key = OnlinePlayController.onlinePauseKey();
        if (key == null || event.getCode() != key || event.isControlDown() || event.isAltDown()
                || event.isShiftDown() || event.isMetaDown() || event.isShortcutDown()) {
            return;
        }
        if (scene.getFocusOwner() instanceof TextInputControl || app.textEditing.textEditor.isFocused()) return;
        app.onlineController.setPaused(!app.onlineController.paused());
        event.consume();
    }

    /** Number keys pick a party member while the map or the party dock has the focus and Select is idle. */
    private void activatePartyMember(Scene scene, KeyEvent event) {
        int number = PartyDock.shortcutNumber(event.getCode());
        if (number == 0 || event.isControlDown() || event.isAltDown()
                || event.isShiftDown() || event.isMetaDown()) return;
        if (embeddedContentHasFocus(scene)
                || scene.getFocusOwner() instanceof TextInputControl || app.textEditing.textEditor.isFocused()) return;
        if (app.state.getActiveTool() != EditorTool.SELECT || app.pointer.laserToolActive || app.canvas.interactionInProgress()) return;
        if (app.onlinePanel == null) return;
        Node focus = scene.getFocusOwner();
        if (focus != app.mapView.dmCanvas && !app.onlinePanel.partyDock().containsFocus(focus)) return;
        if (app.onlinePanel.partyDock().activateNumberShortcut(number)) event.consume();
    }

    private void onKeyPressed(Scene scene, KeyEvent event) {
        if (embeddedContentHasFocus(scene)) return;
        if (event.isControlDown() && event.getCode() == KeyCode.S) {
            app.mapSession.handleSave();
            event.consume();
            return;
        }
        if (app.textEditing.textEditor.isFocused()) {
            return;
        }
        if (event.isControlDown() && event.getCode() == KeyCode.Z) {
            app.editorHistory.undo();
            event.consume();
            return;
        }
        if (event.isControlDown() && event.getCode() == KeyCode.Y) {
            app.editorHistory.redo();
            event.consume();
            return;
        }
        if (scene.getFocusOwner() instanceof TextInputControl) {
            return;
        }
        if (app.pointer.laserToolActive && event.getCode() != KeyCode.ESCAPE && event.getCode() != KeyCode.P
                && event.getCode() != KeyCode.L) {
            return;
        }
        if (handleMapKey(event)) {
            return;
        }
        if (event.getCode() == KeyCode.ESCAPE) {
            if (app.audioControls != null && app.audioControls.closeOverlay()) {
                event.consume();
                return;
            }
            if (app.onlinePanel != null && app.onlinePanel.partyDock().close()) {
                event.consume();
                return;
            }
            app.canvas.cancelActiveTool();
        }
        if (event.getCode() == KeyCode.DELETE || event.getCode() == KeyCode.BACK_SPACE) {
            deleteSelection();
            event.consume();
        }
    }

    /** Level switching, copy and paste, ping, party dock, audio overlay and laser; true when the key was one of them. */
    private boolean handleMapKey(KeyEvent event) {
        boolean plain = !event.isControlDown() && !event.isAltDown() && !event.isShiftDown() && !event.isMetaDown();
        KeyCode code = event.getCode();
        if ((code == KeyCode.PAGE_UP || code == KeyCode.PAGE_DOWN) && app.state.getMultiLevelFile() != null) {
            app.multiLevel.stepLevel(code == KeyCode.PAGE_UP ? 1 : -1);
            event.consume();
            return true;
        }
        if (event.isControlDown() && code == KeyCode.C) {
            if (app.clipboard.copySelection()) {
                event.consume();
            }
            return true;
        }
        if (event.isControlDown() && code == KeyCode.V) {
            if (app.clipboard.pasteSelection()) {
                event.consume();
            }
            return true;
        }
        if (code == KeyCode.P) {
            app.canvas.setPingArmed(true);
            return true;
        }
        if (code == KeyCode.G && plain && app.onlinePanel != null && app.onlinePanel.partyDock().isVisible()) {
            app.onlinePanel.partyDock().toggleOpen();
            event.consume();
            return true;
        }
        if (code == KeyCode.D && plain && app.onlinePanel != null && app.onlinePanel.partyDock().isVisible()
                && app.onlinePanel.partyDock().applyDamageButton().isVisible()) {
            app.onlinePanel.partyDock().applyDamageButton().fire();
            event.consume();
            return true;
        }
        if (code == KeyCode.M && plain) {
            if (app.audioControls != null && Tuning.AUDIO_ENABLED.get()) {
                app.audioControls.toggleOverlay();
                event.consume();
            }
            return true;
        }
        if (code == KeyCode.L && !event.isControlDown() && !event.isAltDown() && !event.isMetaDown()) {
            app.canvas.setLaserToolActive(!app.pointer.laserToolActive);
            event.consume();
            return true;
        }
        return false;
    }

    /**
     * Deletes the selected measurement, else the group, token, text box, effect, light or unlocked image layer that is
     * selected.
     */
    private void deleteSelection() {
        var state = app.state;
        if (state.getSelectedMeasurementId() != null && app.onlineController != null && app.onlineController.server() != null) {
            var server = app.onlineController.server();
            server.measurements().stream().filter(m -> m.id().equals(state.getSelectedMeasurementId()))
                    .findFirst().ifPresent(m -> server.dmMeasurement(m, true));
            state.setSelectedMeasurementId(null);
            app.renderDm();
            return;
        }
        app.groupSelection.finishNudge();
        app.groupSelection.pruneGroup();
        if (!state.getGroupKeys().isEmpty()) {
            app.groupSelection.deleteGroup();
        } else if (app.tokenEditing.findToken(state.getSelectedTokenId()) != null) {
            app.tokenEditing.removeToken(state.getSelectedTokenId());
        } else if (app.textEditing.findTextBox(state.getSelectedTextId()) != null) {
            app.textEditing.deleteSelectedText();
        } else if (app.overlayEditing.findOverlay(state.getSelectedOverlayId()) != null) {
            app.overlayEditing.deleteSelectedOverlay();
        } else if (state.getSelectedLight() != null && app.lightEditing.findLightById(state.getSelectedLight().getId()) != null) {
            app.lightEditing.removeLight(state.getSelectedLight().getId());
        } else if (state.getSelectedLayer() != null && !app.imageLayers.isImageLayerLocked()) {
            app.imageLayers.deleteSelectedLayer();
        }
    }
}
