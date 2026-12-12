package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.PortalSight;
import dmmt.model.Tuning;
import dmmt.render.CanvasMapRenderer;
import dmmt.ui.Dialogs;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.paint.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javafx.scene.shape.StrokeLineCap;

/**
 * Editing walls, doors and windows: drawing wall chains, suggesting and placing one-tile portals on walls, erasing,
 * toggling and retyping interactables, and their previews.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class WallPortalEditing {
    private final EditorState state;
    private final EditorHistory history;
    private final CanvasMapRenderer renderer;
    private final DmMapView view;
    private final MapPointer pointer;
    private final MapContextMenu contextMenu;
    private final StatusReporter reporter;
    private final Host host;
    DmProject.WallSegment draftWall;
    /** One-tile door/window suggested on the wall under the cursor when the current portal stroke was pressed. */
    PortalSuggestion pressedPortalSuggestion;
    String lastDoorToggleId;
    long lastDoorToggleNanos;

    /** What wall and door editing needs from the rest of the editor. */
    interface Host {
        /** Shift is held over the map, so room previews and wall snapping show the hide variant. */
        boolean roomHidePreview();

        /** A text box is being edited on the map. */
        boolean editingText();

        /** A light lies within {@code radius} of the map point; lights win clicks over door lines. */
        boolean lightNear(double worldX, double worldY, double radius);

        /** The online measuring tool is active. */
        boolean measuring();

        /** A light, image layer or effect is being dragged or resized, or the player viewport is being dragged. */
        boolean dragInProgress();

        /** The wall layer button of the DM controls; null until the controls exist. */
        ToggleButton wallLayerToggle();

        void updateCanvasCursor();
    }

    WallPortalEditing(EditingContext context, Host host) {
        this.state = context.state();
        this.history = context.history();
        this.renderer = context.renderer();
        this.view = context.view();
        this.pointer = context.pointer();
        this.contextMenu = context.contextMenu();
        this.reporter = context.reporter();
        this.host = host;
    }

    double[] snapWallPoint(double worldX, double worldY, boolean free) {
        if (free) {
            return new double[]{worldX, worldY};
        }
        double step = state.getProject().getMap().getGrid().getPixelsPerCell() / 2.0;
        return new double[]{Math.round(worldX / step) * step, Math.round(worldY / step) * step};
    }

    void placeWallPoint(double worldX, double worldY, boolean free) {
        double[] point = snapWallPoint(worldX, worldY, free);
        if (draftWall != null) {
            if (EditorMath.distance(draftWall.getX1(), draftWall.getY1(), point[0], point[1]) < 2) {
                return;
            }
            DmProject.WallSegment wall = DmProject.WallSegment.builder()
                    .x1(draftWall.getX1()).y1(draftWall.getY1()).x2(point[0]).y2(point[1]).build();
            history.executeWithFog("Add wall", () -> state.getProject().getWalls().add(wall),
                    () -> state.getProject().getWalls().remove(wall));
        }
        draftWall = DmProject.WallSegment.builder()
                .x1(point[0]).y1(point[1]).x2(point[0]).y2(point[1]).build();
    }

    void finishWallDraw() {
        DmProject.WallSegment wall = draftWall;
        PortalSuggestion suggestion = pressedPortalSuggestion;
        draftWall = null;
        pressedPortalSuggestion = null;
        boolean portalTool = state.getActiveTool() == EditorTool.DOOR_DRAW || state.getActiveTool() == EditorTool.WINDOW_DRAW;
        if (EditorMath.distance(wall.getX1(), wall.getY1(), wall.getX2(), wall.getY2()) < 2) {
            if (portalTool && suggestion != null) {
                placeSuggestedPortal(suggestion, state.getActiveTool() == EditorTool.DOOR_DRAW ? "door" : "window");
            }
            return;
        }
        if (portalTool) {
            DmProject.Interactable portal = DmProject.Interactable.builder()
                    .id("portal-" + UUID.randomUUID())
                    .type(state.getActiveTool() == EditorTool.DOOR_DRAW ? "door" : "window")
                    .x1(wall.getX1()).y1(wall.getY1()).x2(wall.getX2()).y2(wall.getY2()).build();
            history.executeWithFog("Add " + portal.getType(), () -> state.getProject().getInteractables().add(portal),
                    () -> state.getProject().getInteractables().remove(portal));
        } else {
            history.execute("Add wall", () -> state.getProject().getWalls().add(wall), () -> state.getProject().getWalls().remove(wall));
        }
    }

    record PortalSuggestion(DmProject.WallSegment wall, double x1, double y1, double x2, double y2) {
    }

    /** One-tile door/window on the wall nearest the cursor, or {@code null} when no wall is close enough. */
    PortalSuggestion suggestPortalOnWall(double worldX, double worldY, double zoom) {
        if (!renderer.isWallLayerVisible()) {
            return null;
        }
        double tile = state.getProject().getMap().getGrid().getPixelsPerCell();
        if (tile <= 0) {
            return null;
        }
        double tolerance = Tuning.WALL_PICK_RADIUS.get() / Math.max(0.01, zoom);
        DmProject.WallSegment nearest = null;
        double best = tolerance;
        for (DmProject.WallSegment wall : state.getProject().getWalls()) {
            if (EditorMath.distance(wall.getX1(), wall.getY1(), wall.getX2(), wall.getY2()) < 2) {
                continue;
            }
            double d = distanceToSegment(worldX, worldY, wall);
            if (d <= best) {
                best = d;
                nearest = wall;
            }
        }
        if (nearest == null) {
            return null;
        }
        double dx = nearest.getX2() - nearest.getX1();
        double dy = nearest.getY2() - nearest.getY1();
        double length = Math.hypot(dx, dy);
        double[] run = collinearWallRun(nearest, length);
        double ux = dx / length;
        double uy = dy / length;
        if (run[1] - run[0] < tile - 1e-6) {
            return new PortalSuggestion(nearest,
                    nearest.getX1() + ux * run[0], nearest.getY1() + uy * run[0],
                    nearest.getX1() + ux * run[1], nearest.getY1() + uy * run[1]);
        }
        double half = tile / 2.0;
        double start = (worldX - nearest.getX1()) * ux + (worldY - nearest.getY1()) * uy - half;
        boolean horizontal = Math.abs(dy) < 1e-6;
        boolean vertical = Math.abs(dx) < 1e-6;
        if (horizontal || vertical) {
            double origin = horizontal ? nearest.getX1() : nearest.getY1();
            double sign = Math.signum(horizontal ? dx : dy);
            double low = sign > 0 ? origin + start : origin - start - tile;
            low = Math.round(low / half) * half;
            start = sign > 0 ? low - origin : origin - low - tile;
        } else {
            start = Math.round(start / half) * half;
        }
        start = EditorMath.clamp(start, run[0], run[1] - tile);
        return new PortalSuggestion(nearest,
                nearest.getX1() + ux * start, nearest.getY1() + uy * start,
                nearest.getX1() + ux * (start + tile), nearest.getY1() + uy * (start + tile));
    }

    /**
     * Extent, measured along {@code base} from its first endpoint, of the continuous line formed by {@code base}
     * and every collinear wall that touches or overlaps it (directly or through other such walls).
     */
    double[] collinearWallRun(DmProject.WallSegment base, double length) {
        double eps = 0.5;
        double ux = (base.getX2() - base.getX1()) / length;
        double uy = (base.getY2() - base.getY1()) / length;
        List<double[]> intervals = new ArrayList<>();
        for (DmProject.WallSegment wall : state.getProject().getWalls()) {
            double off1 = Math.abs((wall.getX1() - base.getX1()) * uy - (wall.getY1() - base.getY1()) * ux);
            double off2 = Math.abs((wall.getX2() - base.getX1()) * uy - (wall.getY2() - base.getY1()) * ux);
            if (off1 > eps || off2 > eps) {
                continue;
            }
            double a = (wall.getX1() - base.getX1()) * ux + (wall.getY1() - base.getY1()) * uy;
            double b = (wall.getX2() - base.getX1()) * ux + (wall.getY2() - base.getY1()) * uy;
            intervals.add(new double[]{Math.min(a, b), Math.max(a, b)});
        }
        double lo = 0;
        double hi = length;
        boolean grown = true;
        while (grown) {
            grown = false;
            for (double[] interval : intervals) {
                if (interval[0] <= hi + eps && interval[1] >= lo - eps
                        && (interval[0] < lo || interval[1] > hi)) {
                    lo = Math.min(lo, interval[0]);
                    hi = Math.max(hi, interval[1]);
                    grown = true;
                }
            }
        }
        return new double[]{lo, hi};
    }

    /** Pieces of {@code wall} left after cutting out the portal span, or {@code null} if the wall does not run through it. */
    static List<DmProject.WallSegment> cutWallAroundPortal(DmProject.WallSegment wall,
                                                           double px1, double py1, double px2, double py2) {
        double eps = 0.5;
        double dx = px2 - px1;
        double dy = py2 - py1;
        double span = Math.hypot(dx, dy);
        if (span < 1e-9) {
            return null;
        }
        double ux = dx / span;
        double uy = dy / span;
        double off1 = Math.abs((wall.getX1() - px1) * uy - (wall.getY1() - py1) * ux);
        double off2 = Math.abs((wall.getX2() - px1) * uy - (wall.getY2() - py1) * ux);
        if (off1 > eps || off2 > eps) {
            return null;
        }
        double a = (wall.getX1() - px1) * ux + (wall.getY1() - py1) * uy;
        double b = (wall.getX2() - px1) * ux + (wall.getY2() - py1) * uy;
        if (Math.max(a, b) <= eps || Math.min(a, b) >= span - eps) {
            return null;
        }
        List<DmProject.WallSegment> pieces = new ArrayList<>();
        double nearEnd = a < b ? 0 : span;
        double farEnd = a < b ? span : 0;
        if (Math.abs(nearEnd - a) > eps && (a < b ? a < nearEnd : a > nearEnd)) {
            pieces.add(DmProject.WallSegment.builder().x1(wall.getX1()).y1(wall.getY1())
                    .x2(px1 + ux * nearEnd).y2(py1 + uy * nearEnd).build());
        }
        if (Math.abs(b - farEnd) > eps && (a < b ? b > farEnd : b < farEnd)) {
            pieces.add(DmProject.WallSegment.builder().x1(px1 + ux * farEnd).y1(py1 + uy * farEnd)
                    .x2(wall.getX2()).y2(wall.getY2()).build());
        }
        return pieces;
    }

    void placeSuggestedPortal(PortalSuggestion suggestion, String type) {
        DmProject.Interactable portal = DmProject.Interactable.builder()
                .id("portal-" + UUID.randomUUID())
                .type(type)
                .x1(suggestion.x1()).y1(suggestion.y1()).x2(suggestion.x2()).y2(suggestion.y2()).build();
        List<DmProject.WallSegment> before = new ArrayList<>(state.getProject().getWalls());
        List<DmProject.WallSegment> after = new ArrayList<>();
        for (DmProject.WallSegment wall : before) {
            List<DmProject.WallSegment> pieces = cutWallAroundPortal(wall,
                    suggestion.x1(), suggestion.y1(), suggestion.x2(), suggestion.y2());
            if (pieces == null) {
                after.add(wall);
            } else {
                after.addAll(pieces);
            }
        }
        history.executeWithFog("Add " + type, () -> {
            state.getProject().getWalls().clear();
            state.getProject().getWalls().addAll(after);
            state.getProject().getInteractables().add(portal);
        }, () -> {
            state.getProject().getInteractables().remove(portal);
            state.getProject().getWalls().clear();
            state.getProject().getWalls().addAll(before);
        });
    }

    PortalSuggestion previewPortalSuggestion() {
        if (state.getActiveTool() != EditorTool.DOOR_DRAW && state.getActiveTool() != EditorTool.WINDOW_DRAW) {
            return null;
        }
        if (draftWall != null) {
            return EditorMath.distance(draftWall.getX1(), draftWall.getY1(), draftWall.getX2(), draftWall.getY2()) < 2
                    ? pressedPortalSuggestion : null;
        }
        if (!pointer.hoverInsideCanvas || !pointer.geometryPreviewHover || host.roomHidePreview() || host.editingText()
                || pointer.panningDmCamera || pointer.pingArmed || pointer.laserToolActive) {
            return null;
        }
        return suggestPortalOnWall(pointer.hoverWorldX, pointer.hoverWorldY, state.getProject().getViews().getDmCamera().getZoom());
    }

    void drawPortalSuggestion(GraphicsContext gc, PortalSuggestion suggestion) {
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = view.dmFogCanvas.getWidth();
        double h = view.dmFogCanvas.getHeight();
        double sx1 = renderer.worldToScreenX(suggestion.x1(), w, camera);
        double sy1 = renderer.worldToScreenY(suggestion.y1(), h, camera);
        double sx2 = renderer.worldToScreenX(suggestion.x2(), w, camera);
        double sy2 = renderer.worldToScreenY(suggestion.y2(), h, camera);
        gc.save();
        gc.setStroke(Color.web("#FFD24A", 0.95));
        gc.setLineWidth(6);
        gc.setLineCap(StrokeLineCap.BUTT);
        gc.strokeLine(sx1, sy1, sx2, sy2);
        gc.setFill(Color.web("#FFD24A"));
        gc.fillOval(sx1 - 4, sy1 - 4, 8, 8);
        gc.fillOval(sx2 - 4, sy2 - 4, 8, 8);
        gc.restore();
    }

    record EraseTarget(DmProject.WallSegment wall, DmProject.Interactable portal) {
    }

    EraseTarget pickEraseTarget(double worldX, double worldY, double zoom) {
        if (!renderer.isWallLayerVisible()) {
            return null;
        }
        DmProject.Interactable badge = pickInteractableBadge(worldX, worldY);
        if (badge != null) {
            return new EraseTarget(null, badge);
        }
        double tolerance = Tuning.WALL_PICK_RADIUS.get() / Math.max(0.01, zoom);
        DmProject.WallSegment nearest = null;
        double best = tolerance;
        for (DmProject.WallSegment wall : state.getProject().getWalls()) {
            double d = distanceToSegment(worldX, worldY, wall);
            if (d <= best) {
                best = d;
                nearest = wall;
            }
        }
        DmProject.Interactable portal = pickInteractableLine(worldX, worldY);
        if (portal != null && EditorMath.pointToSegmentDistance(worldX, worldY,
                portal.getX1(), portal.getY1(), portal.getX2(), portal.getY2()) <= best) {
            return new EraseTarget(null, portal);
        }
        return nearest == null ? null : new EraseTarget(nearest, null);
    }

    void eraseWallAt(double worldX, double worldY, double zoom) {
        EraseTarget target = pickEraseTarget(worldX, worldY, zoom);
        if (target == null) {
            return;
        }
        if (target.portal() != null) {
            deleteInteractable(target.portal());
        } else {
            DmProject.WallSegment wall = target.wall();
            int index = state.getProject().getWalls().indexOf(wall);
            history.executeWithFog("Erase wall", () -> state.getProject().getWalls().remove(wall),
                    () -> state.getProject().getWalls().add(Math.min(index, state.getProject().getWalls().size()), wall));
        }
    }

    void deleteInteractable(DmProject.Interactable portal) {
        int index = state.getProject().getInteractables().indexOf(portal);
        if (index < 0) {
            return;
        }
        DmProject.WallSegment wall = DmProject.WallSegment.builder()
                .x1(portal.getX1()).y1(portal.getY1()).x2(portal.getX2()).y2(portal.getY2()).build();
        history.executeWithFog("Delete " + portal.getType(), () -> {
            state.getProject().getInteractables().remove(portal);
            state.getProject().getWalls().add(wall);
        }, () -> {
            state.getProject().getWalls().removeIf(existing -> existing == wall);
            state.getProject().getInteractables().add(Math.min(index, state.getProject().getInteractables().size()), portal);
        });
    }

    void drawErasePreview(GraphicsContext gc) {
        if (!pointer.hoverInsideCanvas || !pointer.geometryPreviewHover || host.editingText()
                || pointer.panningDmCamera || pointer.pingArmed || pointer.laserToolActive) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        EraseTarget target = pickEraseTarget(pointer.hoverWorldX, pointer.hoverWorldY, camera.getZoom());
        if (target == null) {
            return;
        }
        double x1 = target.portal() == null ? target.wall().getX1() : target.portal().getX1();
        double y1 = target.portal() == null ? target.wall().getY1() : target.portal().getY1();
        double x2 = target.portal() == null ? target.wall().getX2() : target.portal().getX2();
        double y2 = target.portal() == null ? target.wall().getY2() : target.portal().getY2();
        double w = view.dmFogCanvas.getWidth();
        double h = view.dmFogCanvas.getHeight();
        double sx1 = renderer.worldToScreenX(x1, w, camera);
        double sy1 = renderer.worldToScreenY(y1, h, camera);
        double sx2 = renderer.worldToScreenX(x2, w, camera);
        double sy2 = renderer.worldToScreenY(y2, h, camera);
        gc.save();
        gc.setStroke(Color.web("#FF6B6B", 0.95));
        gc.setLineWidth(8);
        gc.setLineCap(StrokeLineCap.ROUND);
        gc.strokeLine(sx1, sy1, sx2, sy2);
        if (target.portal() != null) {
            double radius = CanvasMapRenderer.INTERACTABLE_BADGE_RADIUS + 3;
            gc.setLineWidth(3);
            gc.strokeOval((sx1 + sx2) / 2 - radius, (sy1 + sy2) / 2 - radius, radius * 2, radius * 2);
        }
        gc.restore();
    }

    double distanceToSegment(double px, double py, DmProject.WallSegment wall) {
        double dx = wall.getX2() - wall.getX1();
        double dy = wall.getY2() - wall.getY1();
        double lengthSq = dx * dx + dy * dy;
        double t = lengthSq == 0 ? 0 : EditorMath.clamp(((px - wall.getX1()) * dx + (py - wall.getY1()) * dy) / lengthSq, 0, 1);
        return EditorMath.distance(px, py, wall.getX1() + t * dx, wall.getY1() + t * dy);
    }

    boolean toggleInteractable(DmProject.Interactable target) {
        if (target == null) {
            return false;
        }
        String previous = target.getState();
        String next = "open".equalsIgnoreCase(previous) ? "closed" : "open";
        String interactableId = target.getId();
        history.executeWithFog(
                "Toggle " + target.getType(),
                () -> setInteractableState(interactableId, next),
                () -> setInteractableState(interactableId, previous)
        );
        reporter.status("Set " + target.getType() + " to " + target.getState());
        return true;
    }

    void changeInteractableType(DmProject.Interactable portal, String type) {
        if (portal == null || !List.of("door", "window").contains(type) || type.equals(portal.getType())) {
            return;
        }
        String before = portal.getType();
        history.executeWithFog("Change portal type", () -> portal.setType(type), () -> portal.setType(before));
    }

    void showInteractableContextMenu(DmProject.Interactable portal, double screenX, double screenY) {
        ContextMenu menu = new ContextMenu();
        CheckMenuItem locked = new CheckMenuItem("Locked");
        locked.setSelected(portal.isLocked());
        locked.setOnAction(e -> {
            boolean before = portal.isLocked();
            boolean after = locked.isSelected();
            history.executeWithFog("Set portal lock", () -> portal.setLocked(after), () -> portal.setLocked(before));
        });
        menu.getItems().addAll(locked, new SeparatorMenuItem());
        ToggleGroup types = new ToggleGroup();
        for (String type : List.of("door", "window")) {
            RadioMenuItem item = new RadioMenuItem(type.equals("door") ? "Door" : "Window");
            item.setToggleGroup(types);
            item.setSelected(type.equalsIgnoreCase(portal.getType()));
            item.setOnAction(e -> changeInteractableType(portal, type));
            menu.getItems().add(item);
        }
        menu.getItems().addAll(new SeparatorMenuItem(), sightMenu(portal));
        MenuItem delete = new MenuItem("Delete");
        delete.setOnAction(e -> deleteInteractable(portal));
        menu.getItems().addAll(new SeparatorMenuItem(), delete);
        contextMenu.show(menu, screenX, screenY);
    }

    private static final double[] SIGHT_PRESETS = {0, 1, 2, 3, 5, 10};

    /** How far tokens see past the portal while it is open: the settings default, a preset, unlimited or a custom distance. */
    private Menu sightMenu(DmProject.Interactable portal) {
        boolean window = "window".equalsIgnoreCase(portal.getType());
        Menu menu = new Menu(window ? "Vision past window" : "Vision past door");
        ToggleGroup group = new ToggleGroup();
        Double own = portal.getSightTiles();
        double fallback = window ? Tuning.FOG_WINDOW_SIGHT_TILES.get() : Tuning.FOG_DOOR_SIGHT_TILES.get();
        menu.getItems().add(sightItem(portal, group, "Default (" + sightLabel(fallback) + ")", null, own == null));
        menu.getItems().add(new SeparatorMenuItem());
        boolean matched = own == null;
        for (double tiles : SIGHT_PRESETS) {
            boolean selected = own != null && own == tiles;
            matched |= selected;
            menu.getItems().add(sightItem(portal, group, sightLabel(tiles), tiles, selected));
        }
        boolean unlimited = own != null && own >= PortalSight.UNLIMITED_TILES;
        matched |= unlimited;
        menu.getItems().add(sightItem(portal, group, "Unlimited", PortalSight.UNLIMITED_TILES, unlimited));
        RadioMenuItem custom = new RadioMenuItem(matched ? "Custom…" : "Custom (" + sightLabel(own) + ")…");
        custom.setToggleGroup(group);
        custom.setSelected(!matched);
        custom.setOnAction(e -> askCustomSight(portal, window));
        menu.getItems().add(custom);
        return menu;
    }

    private RadioMenuItem sightItem(DmProject.Interactable portal, ToggleGroup group, String label, Double tiles, boolean selected) {
        RadioMenuItem item = new RadioMenuItem(label);
        item.setToggleGroup(group);
        item.setSelected(selected);
        item.setOnAction(e -> setSightTiles(portal, tiles));
        return item;
    }

    private void askCustomSight(DmProject.Interactable portal, boolean window) {
        Double own = portal.getSightTiles();
        String initial = own == null || own >= PortalSight.UNLIMITED_TILES ? "" : sightNumber(own);
        Dialogs.askText(view.dmCanvas.getScene().getWindow(), window ? "Vision past window" : "Vision past door",
                        "How many tiles from the token can it see through the " + (window ? "window" : "door") + " while it is open?",
                        MaterialDesignE.EYE_OUTLINE, "Set", initial, text -> {
                            Double tiles = parseSightTiles(text);
                            return tiles == null ? "Enter a number of tiles from 0 to " + sightNumber(PortalSight.UNLIMITED_TILES) + "." : null;
                        })
                .map(WallPortalEditing::parseSightTiles)
                .ifPresent(tiles -> setSightTiles(portal, tiles));
    }

    /** The typed number of tiles, or null when it is not a number from 0 to the unlimited distance. */
    static Double parseSightTiles(String text) {
        try {
            double tiles = Double.parseDouble(text.trim().replace(',', '.'));
            return Double.isFinite(tiles) && tiles >= 0 && tiles <= PortalSight.UNLIMITED_TILES ? tiles : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    void setSightTiles(DmProject.Interactable portal, Double tiles) {
        Double before = portal.getSightTiles();
        if (Objects.equals(before, tiles)) {
            return;
        }
        history.executeWithFog("Set " + portal.getType() + " vision", () -> portal.setSightTiles(tiles),
                () -> portal.setSightTiles(before));
    }

    private static String sightLabel(double tiles) {
        if (tiles >= PortalSight.UNLIMITED_TILES) {
            return "unlimited";
        }
        return sightNumber(tiles) + (tiles == 1 ? " tile" : " tiles");
    }

    private static String sightNumber(double tiles) {
        return tiles == Math.rint(tiles) ? String.valueOf((long) tiles) : String.valueOf(tiles);
    }

    /** Door/window whose icon badge (drawn at the middle of the door line) is under the given world point. */
    DmProject.Interactable pickInteractableBadge(double worldX, double worldY) {
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        double tolerance = (CanvasMapRenderer.INTERACTABLE_BADGE_RADIUS + 3) / zoom;
        DmProject.Interactable nearest = null;
        double best = tolerance;
        for (DmProject.Interactable interactable : state.getProject().getInteractables()) {
            double d = EditorMath.distance(worldX, worldY,
                    (interactable.getX1() + interactable.getX2()) / 2.0,
                    (interactable.getY1() + interactable.getY2()) / 2.0);
            if (d <= best) {
                best = d;
                nearest = interactable;
            }
        }
        return nearest;
    }

    /** Door/window whose line is within a few screen pixels of the given world point. */
    DmProject.Interactable pickInteractableLine(double worldX, double worldY) {
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        DmProject.Interactable nearest = null;
        double best = Tuning.WALL_PICK_RADIUS.get() / zoom;
        for (DmProject.Interactable interactable : state.getProject().getInteractables()) {
            double d = EditorMath.pointToSegmentDistance(worldX, worldY, interactable.getX1(), interactable.getY1(), interactable.getX2(), interactable.getY2());
            if (d <= best) {
                best = d;
                nearest = interactable;
            }
        }
        return nearest;
    }

    /** Door/window under the mouse in Select mode, respecting the same priority as clicks (badge, light, line). */
    DmProject.Interactable pickInteractableForClick(double worldX, double worldY) {
        if (!renderer.isWallLayerVisible()) {
            return null;
        }
        DmProject.Interactable badge = pickInteractableBadge(worldX, worldY);
        if (badge != null) {
            return badge;
        }
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        if (host.lightNear(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / zoom)) {
            return null;
        }
        return pickInteractableLine(worldX, worldY);
    }

    String hoveredInteractableId() {
        if (!pointer.hoverInsideCanvas || pointer.pingArmed || pointer.laserToolActive || host.measuring() || state.getActiveTool() != EditorTool.SELECT
                || pointer.panningDmCamera || host.dragInProgress()) {
            return null;
        }
        DmProject.Interactable hovered = pickInteractableForClick(pointer.hoverWorldX, pointer.hoverWorldY);
        return hovered == null ? null : hovered.getId();
    }

    void setInteractableState(String interactableId, String newState) {
        for (DmProject.Interactable interactable : state.getProject().getInteractables()) {
            if (interactableId.equals(interactable.getId())) {
                interactable.setState(newState);
                return;
            }
        }
    }

    void setWallLayerVisible(boolean visible) {
        renderer.setWallLayerVisible(visible);
        if (host.wallLayerToggle() != null && host.wallLayerToggle().isSelected() != visible) {
            host.wallLayerToggle().setSelected(visible);
        }
        host.updateCanvasCursor();
        reporter.status(visible ? "Wall layer shown (walls, doors and windows)." : "Wall layer hidden — doors and windows can't be clicked until it is shown again.");
    }

    /**
     * Select tool click on a door or window: toggles it open or closed; false when there is none. Repeats within the
     * debounce time are mouse switch chatter and ignored; real double clicks toggle twice.
     */
    boolean toggleInteractableAt(double worldX, double worldY) {
        DmProject.Interactable door = pickInteractableForClick(worldX, worldY);
        if (door == null) {
            return false;
        }
        long nowNanos = System.nanoTime();
        boolean chatter = door.getId() != null && door.getId().equals(lastDoorToggleId)
                && nowNanos - lastDoorToggleNanos < (Tuning.DOOR_DEBOUNCE_MS.get() * 1_000_000L);
        if (!chatter) {
            toggleInteractable(door);
            lastDoorToggleId = door.getId();
            lastDoorToggleNanos = nowNanos;
        }
        return true;
    }

    /**
     * Preview of the wall tools: the door or window suggested on the wall under the cursor, or the draft segment. In a
     * wall chain the draft runs from the last point to the hover point while the pointer is over the map.
     */
    void drawDraftPreview(GraphicsContext gc) {
        PortalSuggestion portalSuggestion = previewPortalSuggestion();
        boolean chain = state.getActiveTool() == EditorTool.WALL_DRAW;
        if (portalSuggestion != null) {
            drawPortalSuggestion(gc, portalSuggestion);
            return;
        }
        if (draftWall == null || chain && !(pointer.hoverInsideCanvas && pointer.geometryPreviewHover && !pointer.panningDmCamera
                && !pointer.pingArmed && !pointer.laserToolActive)) {
            return;
        }
        DmProject.CameraState wallCamera = state.getProject().getViews().getDmCamera();
        double ww = view.dmFogCanvas.getWidth();
        double wh = view.dmFogCanvas.getHeight();
        double[] endpoint = chain
                ? snapWallPoint(pointer.hoverWorldX, pointer.hoverWorldY, host.roomHidePreview())
                : new double[]{draftWall.getX2(), draftWall.getY2()};
        double x1 = renderer.worldToScreenX(draftWall.getX1(), ww, wallCamera);
        double y1 = renderer.worldToScreenY(draftWall.getY1(), wh, wallCamera);
        double x2 = renderer.worldToScreenX(endpoint[0], ww, wallCamera);
        double y2 = renderer.worldToScreenY(endpoint[1], wh, wallCamera);
        gc.setStroke(Color.web("#FFD24A"));
        gc.setLineWidth(3);
        gc.strokeLine(x1, y1, x2, y2);
        if (chain) {
            gc.setFill(Color.web("#FFD24A"));
            gc.fillOval(x1 - 4, y1 - 4, 8, 8);
            gc.fillOval(x2 - 4, y2 - 4, 8, 8);
        }
    }
}
