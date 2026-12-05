package dmmt.app;

import dmmt.app.editor.EditorTool;
import dmmt.online.OnlineMeasurement;
import dmmt.ui.OnlineMeasurementOverlay;
import java.util.Objects;
import java.util.UUID;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;

/**
 * Measurements shared with online players: the measure mode and its draft, deleting a measurement at its x and moving
 * one with Select. Measuring takes the mouse before the active tool sees it, through event filters on the DM canvas.
 * <p>Runs on the JavaFX application thread.
 */
final class OnlineMeasuring {
    private final DungeonMasterMapToolApplication app;
    String measureMode;
    OnlineMeasurement measureDraft;
    private boolean measureDraftPublished;
    private long measureLastSend;
    OnlineMeasurement measurementDrag;
    private double measurementStartX;
    private double measurementStartY;
    private String measurementMapKey;

    OnlineMeasuring(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /** Registers the measuring filters on the DM canvas; called once while the canvas input is installed. */
    void installFilters() {
        app.mapView.dmCanvas.addEventFilter(MouseEvent.MOUSE_PRESSED, this::startDraft);
        app.mapView.dmCanvas.addEventFilter(MouseEvent.MOUSE_DRAGGED, this::extendDraft);
        app.mapView.dmCanvas.addEventFilter(MouseEvent.MOUSE_RELEASED, this::finishDraft);
        app.mapView.dmCanvas.addEventFilter(MouseEvent.MOUSE_PRESSED, this::pressMeasurement);
        app.mapView.dmCanvas.addEventFilter(MouseEvent.MOUSE_DRAGGED, this::dragMeasurement);
        app.mapView.dmCanvas.addEventFilter(MouseEvent.MOUSE_RELEASED, this::releaseMeasurement);
    }

    /** Measure mode press: deletes the measurement whose x was hit, or starts a draft. */
    private void startDraft(MouseEvent event) {
        if (measureMode == null || app.state.getProject() == null || app.onlineController == null || app.onlineController.server() == null
                || event.getButton() != MouseButton.PRIMARY) return;
        if (!app.onlineController.server().isPublished(app.onlineController.mapKey())) {
            app.status("Go to a map online players are on before using online measurements.");
            event.consume();
            return;
        }
        app.mapView.dmCanvas.requestFocus();
        var camera = app.state.getProject().getViews().getDmCamera();
        var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.mapView.dmCanvas.getWidth(), app.mapView.dmCanvas.getHeight(), camera);
        var deleteHit = OnlineMeasurementOverlay.pickDelete(app.onlineController.server().measurements(),
                point.x(), point.y(), camera.getZoom());
        if (deleteHit != null) {
            app.onlineController.server().dmMeasurement(deleteHit, true);
        } else {
            measureDraft = new OnlineMeasurement("dm-" + UUID.randomUUID(), "dm", measureMode,
                    point.x(), point.y(), point.x(), point.y(), OverlayEditing.toHex(app.controls.measureColorPicker.getValue()));
            measureDraftPublished = false;
            measureLastSend = 0;
            measurementMapKey = app.onlineController.mapKey();
        }
        event.consume();
        app.renderDm();
    }

    /** Drags the draft's end point and shares it with players at most ten times a second. */
    private void extendDraft(MouseEvent event) {
        if (measureDraft == null) return;
        event.consume();
        if (app.onlineController == null || app.onlineController.server() == null
                || !Objects.equals(measurementMapKey, app.onlineController.mapKey())) {
            cancelMeasureDraft();
            return;
        }
        var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.mapView.dmCanvas.getWidth(), app.mapView.dmCanvas.getHeight(),
                app.state.getProject().getViews().getDmCamera());
        measureDraft = new OnlineMeasurement(measureDraft.id(), "dm", measureDraft.kind(),
                measureDraft.x1(), measureDraft.y1(), point.x(), point.y(), measureDraft.color());
        long now = System.currentTimeMillis();
        if (now - measureLastSend >= 100) {
            measureLastSend = now;
            measureDraftPublished = app.onlineController.server().dmMeasurementUpsert(measureDraft);
        }
        app.renderDm();
    }

    /** Keeps the finished draft for players, unless the measurement limit is reached. */
    private void finishDraft(MouseEvent event) {
        if (measureDraft == null || event.getButton() != MouseButton.PRIMARY) return;
        event.consume();
        var draft = measureDraft;
        measureDraft = null;
        if (app.onlineController != null && app.onlineController.server() != null
                && Objects.equals(measurementMapKey, app.onlineController.mapKey())
                && !app.onlineController.server().dmMeasurementUpsert(draft)) {
            app.status("Measurement limit reached; delete old measurements.");
        }
        app.renderDm();
    }

    /** Select tool press on a shared measurement: deletes it at its x, or selects it and starts moving it. */
    private void pressMeasurement(MouseEvent event) {
        if (app.state.getProject() == null || app.state.getActiveTool() != EditorTool.SELECT || measureMode != null || app.onlineController == null
                || app.onlineController.server() == null
                || !app.onlineController.server().isPublished(app.onlineController.mapKey())) return;
        var camera = app.state.getProject().getViews().getDmCamera();
        var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.mapView.dmCanvas.getWidth(), app.mapView.dmCanvas.getHeight(), camera);
        var deleteHit = OnlineMeasurementOverlay.pickDelete(app.onlineController.server().measurements(),
                point.x(), point.y(), camera.getZoom());
        if (deleteHit != null && event.getButton() == MouseButton.PRIMARY) {
            app.onlineController.server().dmMeasurement(deleteHit, true);
            app.state.setSelectedMeasurementId(null);
            event.consume();
            app.renderDm();
            return;
        }
        var hit = OnlineMeasurementOverlay.pick(app.onlineController.server().measurements(),
                point.x(), point.y(), 10 / camera.getZoom());
        app.state.setSelectedMeasurementId(hit == null ? null : hit.id());
        if (hit == null) return;
        app.mapView.dmCanvas.requestFocus();
        if (event.getButton() != MouseButton.PRIMARY) return;
        measurementDrag = hit;
        measurementStartX = point.x(); measurementStartY = point.y();
        measurementMapKey = app.onlineController.mapKey();
        event.consume();
        app.renderDm();
    }

    /** Moves the selected measurement with the pointer while players are on this map. */
    private void dragMeasurement(MouseEvent event) {
        if (measurementDrag == null) return;
        if (app.onlineController != null && app.onlineController.server() != null
                && Objects.equals(measurementMapKey, app.onlineController.mapKey())) {
            var point = app.renderer.screenToWorld(event.getX(), event.getY(), app.mapView.dmCanvas.getWidth(), app.mapView.dmCanvas.getHeight(),
                    app.state.getProject().getViews().getDmCamera());
            app.onlineController.server().dmMeasurement(measurementDrag.translate(point.x() - measurementStartX,
                    point.y() - measurementStartY), false);
            app.renderDm();
        }
        event.consume();
    }

    /** Ends moving a measurement. */
    private void releaseMeasurement(MouseEvent event) {
        if (measurementDrag != null) {
            measurementDrag = null;
            event.consume();
        }
    }

    void setMeasureMode(String kind) {
        if (kind == null && measureMode == null) {
            return;
        }
        if (measureMode != null && kind == null || kind != null && !kind.equals(measureMode)) {
            measureDraft = null;
            measureDraftPublished = false;
        }
        measureMode = kind;
        if (kind != null) {
            app.canvas.setPingArmed(false);
            app.canvas.setLaserToolActive(false);
            app.canvas.setActiveTool(EditorTool.SELECT);
            app.status("Measure: drag on the map. Shapes stay until you click their x. Esc leaves the tool.");
        }
        if (app.controls.measureGroup != null) {
            app.controls.measureGroup.getToggles().stream().filter(t -> t.getUserData().equals(kind)).findFirst()
                    .ifPresentOrElse(app.controls.measureGroup::selectToggle, () -> app.controls.measureGroup.selectToggle(null));
        }
        app.indicators.updateToolChip();
        app.canvas.updateCanvasCursor();
    }

    /** Drops an unfinished measurement, also removing it from players if it was already shared. */
    void cancelMeasureDraft() {
        var draft = measureDraft;
        measureDraft = null;
        if (draft != null && measureDraftPublished && app.onlineController != null && app.onlineController.server() != null) {
            app.onlineController.server().dmMeasurement(draft, true);
        }
        measureDraftPublished = false;
        app.renderDm();
    }
}
