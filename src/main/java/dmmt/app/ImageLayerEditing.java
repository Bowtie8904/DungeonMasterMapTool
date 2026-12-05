package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorState;
import dmmt.fx.Icons;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.render.CanvasMapRenderer;
import java.util.Comparator;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;

/**
 * Image layers of the open map: the image layer lock and its banner, picking, moving and resizing a layer with the
 * Select tool, deleting it, and the selection handle.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class ImageLayerEditing {
    private final EditorState state;
    private final EditorHistory history;
    private final CanvasMapRenderer renderer;
    private final DmMapView view;
    private final StatusReporter reporter;
    private final Host host;
    HBox imageUnlockBanner;
    boolean snapLayersToGrid;
    boolean draggingLayer;
    boolean resizingLayer;
    private double dragOffsetX;
    private double dragOffsetY;
    private double startLayerX;
    private double startLayerY;
    private double startLayerWidth;
    private double startLayerHeight;

    /** What image layer editing needs from the rest of the editor. */
    interface Host {
        /** Ends an arrow-key nudge of the selection. */
        void finishNudge();

        void updateCanvasCursor();

        /** The lock button of the image layer controls; null until the controls exist. */
        ToggleButton imageLockToggle();
    }

    ImageLayerEditing(EditingContext context, Host host) {
        this.state = context.state();
        this.history = context.history();
        this.renderer = context.renderer();
        this.view = context.view();
        this.reporter = context.reporter();
        this.host = host;
    }

    boolean isImageLayerLocked() {
        return state.getProject() != null && state.getProject().getMap().imageLayersLockedOrDefault();
    }

    void setImageLayerLocked(boolean locked) {
        host.finishNudge();
        state.getProject().getMap().setImageLayersLocked(locked);
        if (locked) {
            state.setSelectedLayer(null);
            draggingLayer = false;
            resizingLayer = false;
        }
        updateImageLockToggle();
        host.updateCanvasCursor();
        reporter.status(locked ? "Image layer locked — map images can't be moved." : "Image layer unlocked — map images can be moved and resized with Select.");
    }

    HBox createImageUnlockBanner() {
        Label label = new Label("Image layer is unlocked — map images can be moved and resized.");
        label.getStyleClass().add("image-unlock-banner-label");
        Button lockButton = new Button("Lock", Icons.icon(MaterialDesignL.LOCK_OUTLINE));
        lockButton.setOnAction(e -> {
            if (state.getProject() != null) {
                setImageLayerLocked(true);
            }
        });
        HBox banner = new HBox(new FontIcon(MaterialDesignL.LOCK_OPEN_VARIANT_OUTLINE), label, lockButton);
        banner.getStyleClass().add("image-unlock-banner");
        banner.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        banner.setVisible(false);
        imageUnlockBanner = banner;
        return banner;
    }

    void updateImageLockToggle() {
        if (imageUnlockBanner != null) {
            imageUnlockBanner.setVisible(state.getProject() != null && !isImageLayerLocked());
        }
        if (host.imageLockToggle() == null) {
            return;
        }
        boolean locked = isImageLayerLocked();
        if (host.imageLockToggle().isSelected() != locked) {
            host.imageLockToggle().setSelected(locked);
        }
        host.imageLockToggle().setGraphic(Icons.icon(locked ? MaterialDesignL.LOCK_OUTLINE : MaterialDesignL.LOCK_OPEN_VARIANT_OUTLINE));
    }

    /**
     * Select tool press on an image layer: selects the topmost unlocked layer under the cursor and starts resizing it
     * at its corner handle or moving it elsewhere. Clears the selected layer when there is none.
     */
    void pressLayer(double worldX, double worldY, double zoom) {
        state.setSelectedLayer(isImageLayerLocked() ? null : pickTopmostLayer(worldX, worldY));
        DmProject.ImageLayer layer = state.getSelectedLayer();
        if (layer == null) {
            return;
        }
        state.setSelectedLight(null);
        startLayerX = layer.getX();
        startLayerY = layer.getY();
        startLayerWidth = layer.getWidth();
        startLayerHeight = layer.getHeight();
        double handleDistance = EditorMath.distance(worldX, worldY, layer.getX() + layer.getWidth(), layer.getY() + layer.getHeight());
        if (handleDistance < Tuning.LAYER_HANDLE_RADIUS.get() / Math.max(0.01, zoom)) {
            resizingLayer = true;
        } else {
            draggingLayer = true;
            dragOffsetX = worldX - layer.getX();
            dragOffsetY = worldY - layer.getY();
        }
    }

    /** Moves or resizes the selected layer while it is dragged, snapping when layer snapping is on. */
    void dragLayer(double worldX, double worldY) {
        DmProject.ImageLayer layer = state.getSelectedLayer();
        if (layer == null) {
            return;
        }
        if (draggingLayer) {
            layer.setX(snapLayer(worldX - dragOffsetX));
            layer.setY(snapLayer(worldY - dragOffsetY));
        } else if (resizingLayer) {
            layer.setWidth(Math.max(16, snapLayer(worldX) - layer.getX()));
            layer.setHeight(Math.max(16, snapLayer(worldY) - layer.getY()));
        }
    }

    /** Records a finished move or resize of the selected layer as one history step. */
    void recordLayerDrag() {
        DmProject.ImageLayer layer = state.getSelectedLayer();
        if (layer == null || !(draggingLayer || resizingLayer)) {
            return;
        }
        if (EditorMath.same(startLayerX, layer.getX()) && EditorMath.same(startLayerY, layer.getY())
                && EditorMath.same(startLayerWidth, layer.getWidth()) && EditorMath.same(startLayerHeight, layer.getHeight())) {
            return;
        }
        String layerId = layer.getId();
        double beforeX = startLayerX;
        double beforeY = startLayerY;
        double beforeW = startLayerWidth;
        double beforeH = startLayerHeight;
        double afterX = layer.getX();
        double afterY = layer.getY();
        double afterW = layer.getWidth();
        double afterH = layer.getHeight();
        history.execute(
                "Edit image layer",
                () -> applyLayerBounds(layerId, afterX, afterY, afterW, afterH),
                () -> applyLayerBounds(layerId, beforeX, beforeY, beforeW, beforeH)
        );
    }

    void deleteSelectedLayer() {
        DmProject.ImageLayer layer = findLayerById(state.getSelectedLayer() == null ? null : state.getSelectedLayer().getId());
        if (layer == null) {
            state.setSelectedLayer(null);
            return;
        }
        DmProject.ImageLayer backup = cloneLayer(layer);
        history.execute(
                "Delete image layer",
                () -> {
                    state.getProject().getImageLayers().removeIf(l -> l.getId().equals(backup.getId()));
                    if (state.getSelectedLayer() != null && backup.getId().equals(state.getSelectedLayer().getId())) {
                        state.setSelectedLayer(null);
                    }
                },
                () -> {
                    if (findLayerById(backup.getId()) == null) {
                        state.getProject().getImageLayers().add(cloneLayer(backup));
                    }
                    state.setSelectedLayer(findLayerById(backup.getId()));
                }
        );
        reporter.status("Deleted image layer.");
    }

    void drawSelectionHandle(GraphicsContext gc) {
        if (state.getSelectedLayer() == null || isImageLayerLocked()) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double x = renderer.worldToScreenX(state.getSelectedLayer().getX(), view.dmCanvas.getWidth(), camera);
        double y = renderer.worldToScreenY(state.getSelectedLayer().getY(), view.dmCanvas.getHeight(), camera);
        double w = state.getSelectedLayer().getWidth() * camera.getZoom();
        double h = state.getSelectedLayer().getHeight() * camera.getZoom();
        gc.setStroke(Color.YELLOW);
        gc.setLineWidth(2);
        gc.strokeRect(x, y, w, h);
        gc.setFill(Color.YELLOW);
        gc.fillRect(x + w - 6, y + h - 6, 12, 12);
    }

    DmProject.ImageLayer pickTopmostLayer(double worldX, double worldY) {
        return state.getProject().getImageLayers().stream()
                .filter(layer -> contains(layer, worldX, worldY))
                .max(Comparator.comparingInt(DmProject.ImageLayer::getZIndex))
                .orElse(null);
    }

    static boolean contains(DmProject.ImageLayer layer, double x, double y) {
        return x >= layer.getX() && x <= layer.getX() + layer.getWidth()
                && y >= layer.getY() && y <= layer.getY() + layer.getHeight();
    }

    double snapLayer(double value) {
        if (!snapLayersToGrid) {
            return value;
        }
        double step = state.getProject().getMap().getGrid().getPixelsPerCell() / 2.0;
        return Math.round(value / step) * step;
    }

    DmProject.ImageLayer findLayerById(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getImageLayers().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    void applyLayerBounds(String layerId, double x, double y, double width, double height) {
        DmProject.ImageLayer layer = findLayerById(layerId);
        if (layer == null) {
            return;
        }
        layer.setX(x);
        layer.setY(y);
        layer.setWidth(width);
        layer.setHeight(height);
        state.setSelectedLayer(layer);
    }

    static DmProject.ImageLayer cloneLayer(DmProject.ImageLayer source) {
        return DmProject.ImageLayer.builder()
                .id(source.getId())
                .path(source.getPath())
                .x(source.getX())
                .y(source.getY())
                .width(source.getWidth())
                .height(source.getHeight())
                .rotationDeg(source.getRotationDeg())
                .zIndex(source.getZIndex())
                .visible(source.isVisible())
                .build();
    }
}
