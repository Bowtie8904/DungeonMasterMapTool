package dmmt.app;

import java.util.stream.Stream;
import javafx.scene.control.Slider;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Tells DM Link when the editor is in the middle of an edit, so a shared change is neither sent nor applied halfway
 * through a drag, a nudge, a text edit, an effect style change or a slider drag, nor while a modal dialog is open.
 */
final class RemoteEditGuard {

    /** The parts of the editor created after the guard. */
    interface Host {
        /** A pointer gesture on the DM map (drag, resize, draw) is in progress. */
        boolean canvasInteractionInProgress();

        /** The sliders whose drag is one edit (atmosphere and player zoom); entries are null before they are built. */
        Stream<Slider> editSliders();
    }

    private final GroupSelection groupSelection;
    private final TextEditing textEditing;
    private final OverlayEditing overlayEditing;
    private final OverlayControls overlayControls;
    private final Host host;

    RemoteEditGuard(GroupSelection groupSelection, TextEditing textEditing, OverlayEditing overlayEditing,
                    OverlayControls overlayControls, Host host) {
        this.groupSelection = groupSelection;
        this.textEditing = textEditing;
        this.overlayEditing = overlayEditing;
        this.overlayControls = overlayControls;
        this.host = host;
    }

    boolean gestureInProgress() {
        return host.canvasInteractionInProgress() || groupSelection.draggingGroup
                || groupSelection.nudgeStartPositions != null || textEditing.editingTextId != null
                || overlayEditing.overlayStyleBefore != null
                || Stream.concat(host.editSliders(), Stream.of(overlayControls.alphaSlider))
                .anyMatch(slider -> slider != null && slider.isValueChanging());
    }

    static boolean modalShowing() {
        return Window.getWindows().stream().anyMatch(window -> window.isShowing()
                && window instanceof Stage stage && stage.getModality() != Modality.NONE);
    }
}
