package dmmt;

import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.render.CanvasMapRenderer;
import dmmt.service.RoomFillService;
import dmmt.service.Tuning;
import dmmt.render.TextBoxGeometry;
import dmmt.ui.TextBoxEditor;
import javafx.scene.Cursor;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.paint.Color;
import dmmt.service.AppSettings;
import java.util.BitSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Editing text boxes and room labels: the in-place text editor, drawing, picking, moving, resizing and rotating
 * boxes, their style controls and remembered text settings, and their selection outline.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class TextEditing {
    private final EditorState state;
    private final EditorHistory history;
    private final CanvasMapRenderer renderer;
    private final DmMapView view;
    private final MapPointer pointer;
    private final MapContextMenu contextMenu;
    private final StatusReporter reporter;
    private final AppSettings preferences;
    private final TextControls textControls;
    private final ControlsSync controlsSync;
    private final Host host;
    static final String PREF_TEXT_FONT_SIZE = "text.fontSize";
    static final String PREF_TEXT_COLOR = "text.textColor";
    static final String PREF_TEXT_BACKGROUND = "text.backgroundColor";
    static final String PREF_TEXT_BORDER = "text.borderColor";
    static final String PREF_TEXT_ROTATION = "text.rotation";
    static final int TEXT_HANDLE_COUNT = 8;
    TextBoxEditor textEditor;
    String editingTextId;
    boolean editingTextIsNew;
    DmProject.TextBox editingTextBefore;
    DmProject.TextBox draftText;
    double textStartX;
    double textStartY;
    boolean draggingText;
    int resizingTextHandle = -1;
    DmProject.TextBox textDragBefore;
    double textLastX;
    double textLastY;

    /** What text editing needs from the rest of the editor. */
    interface Host {
        /** The room around a map point, as the reveal-room tool sees it; null without fog. */
        RoomFillService.Result roomAt(double worldX, double worldY);

        /** The walls and closed doors that bound rooms, as computed by the last {@link #roomAt}. */
        BitSet roomBarrier();

        /** Drops the room highlight under the pointer. */
        void clearRoomPreview();

        /** Enables the selection buttons of the DM controls for the current selection. */
        void updateSelectionControls();

        void setActiveTool(EditorTool tool);

        void updateCanvasCursor();
    }

    TextEditing(EditingContext context, AppSettings preferences, TextControls textControls, ControlsSync controlsSync,
                Host host) {
        this.state = context.state();
        this.history = context.history();
        this.renderer = context.renderer();
        this.view = context.view();
        this.pointer = context.pointer();
        this.contextMenu = context.contextMenu();
        this.reporter = context.reporter();
        this.preferences = preferences;
        this.textControls = textControls;
        this.controlsSync = controlsSync;
        this.host = host;
    }

    static int textMinFont() {
        return Math.min(Tuning.TEXT_MIN_FONT.get(), Tuning.TEXT_MAX_FONT.get());
    }

    static int textMaxFont() {
        return Math.max(Tuning.TEXT_MIN_FONT.get(), Tuning.TEXT_MAX_FONT.get());
    }

    static int clampFontSize(int size) {
        return Math.max(textMinFont(), Math.min(textMaxFont(), size));
    }

    void initTextEditor() {
        textEditor.setOnContentChanged(() -> {
            DmProject.TextBox box = findTextBox(editingTextId);
            if (box != null) {
                box.setRuns(textEditor.runs());
                if (box.isAutoSize()) {
                    fitTextBox(box);
                    updateTextEditorPlacement();
                }
            }
        });
        textEditor.setOnCaretStyleChanged((size, color) -> syncTextStyleControls(size, color));
        textEditor.setOnFinish(this::commitTextEdit);
    }

    void showTextContextMenu(DmProject.TextBox box, double screenX, double screenY) {
        String id = box.getId();
        ContextMenu menu = new ContextMenu();
        CheckMenuItem visible = new CheckMenuItem("Visible to players");
        visible.setSelected(box.isPlayerVisible());
        visible.setOnAction(e -> {
            boolean value = visible.isSelected();
            executeTextChange(value ? "Show text box to players" : "Hide text box from players", id, b -> b.setPlayerVisible(value));
            DmProject.TextBox current = findTextBox(id);
            if (current != null) {
                syncTextControls(current);
            }
        });
        if (!box.isRoomLabel()) {
            menu.getItems().add(visible);
        }
        MenuItem edit = new MenuItem("Edit text");
        edit.setOnAction(e -> beginTextEdit(box, false));
        MenuItem delete = new MenuItem("Delete text");
        delete.setOnAction(e -> deleteSelectedText());
        menu.getItems().addAll(edit, delete);
        contextMenu.show(menu, screenX, screenY);
    }

    DmProject.TextBox findTextBox(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getTextBoxes().stream().filter(t -> id.equals(t.getId())).findFirst().orElse(null);
    }

    DmProject.TextBox cloneText(DmProject.TextBox source) {
        List<DmProject.TextRun> runs = new ArrayList<>();
        for (DmProject.TextRun run : source.getRuns()) {
            runs.add(DmProject.TextRun.builder().text(run.getText()).fontSize(run.getFontSize()).color(run.getColor()).build());
        }
        return DmProject.TextBox.builder()
                .id(source.getId())
                .x(source.getX())
                .y(source.getY())
                .width(source.getWidth())
                .height(source.getHeight())
                .runs(runs)
                .backgroundColor(source.getBackgroundColor())
                .borderColor(source.getBorderColor())
                .autoSize(source.isAutoSize())
                .playerVisible(source.isPlayerVisible())
                .roomLabel(source.isRoomLabel())
                .roomLabelAnchored(source.isRoomLabelAnchored())
                .roomLabelCenterX(source.getRoomLabelCenterX())
                .roomLabelCenterY(source.getRoomLabelCenterY())
                .build();
    }

    /** Fits an auto-size box to its text; while editing, an empty box is sized for the typing font. */
    void fitTextBox(DmProject.TextBox box) {
        double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
        int emptySize = editingTextId != null && editingTextId.equals(box.getId())
                ? textEditor.typingSize() : textControls.sizeSpinner.getValue();
        renderer.fitTextBox(box, Tuning.TEXT_AUTO_MAX_CELLS.get() * cell, emptySize);
    }

    void setTextAutoSize(boolean enabled) {
        applyTextBoxStyle("Toggle text auto-size", box -> {
            box.setAutoSize(enabled);
            if (enabled) {
                fitTextBox(box);
            }
        });
        if (editingTextId != null) {
            updateTextEditorPlacement();
        }
    }

    DmProject.TextBox cloneTextOrNull(DmProject.TextBox source) {
        return source == null ? null : cloneText(source);
    }

    /** Sets the text box to the given state, inserting it if missing, or removes it when snapshot is null. */
    void applyTextState(String id, DmProject.TextBox snapshot) {
        if (id.equals(editingTextId)) {
            editingTextId = null;
            editingTextBefore = null;
            textEditor.hide();
            renderer.setEditingTextBoxId(null);
        }
        List<DmProject.TextBox> boxes = state.getProject().getTextBoxes();
        int index = -1;
        for (int i = 0; i < boxes.size(); i++) {
            if (id.equals(boxes.get(i).getId())) {
                index = i;
                break;
            }
        }
        if (snapshot == null) {
            if (index >= 0) {
                boxes.remove(index);
            }
            if (id.equals(state.getSelectedTextId())) {
                state.setSelectedTextId(null);
            }
            return;
        }
        DmProject.TextBox copy = cloneText(snapshot);
        if (index >= 0) {
            boxes.set(index, copy);
        } else {
            boxes.add(copy);
        }
    }

    void recordTextChange(String label, String id, DmProject.TextBox before, DmProject.TextBox after) {
        DmProject.TextBox beforeCopy = cloneTextOrNull(before);
        DmProject.TextBox afterCopy = cloneTextOrNull(after);
        history.push(new EditorHistory.Action(
                label,
                () -> applyTextState(id, afterCopy),
                () -> applyTextState(id, beforeCopy)
        ));
    }

    void executeTextChange(String label, String id, Consumer<DmProject.TextBox> mutator) {
        DmProject.TextBox box = findTextBox(id);
        if (box == null) {
            return;
        }
        DmProject.TextBox before = cloneText(box);
        mutator.accept(box);
        if (box.isAutoSize()) {
            fitTextBox(box);
        }
        if (!before.equals(box)) {
            recordTextChange(label, id, before, cloneText(box));
        }
    }

    DmProject.TextBox pickTextBox(double worldX, double worldY) {
        if (!state.getProject().isTextLayerVisible()) {
            return null;
        }
        List<DmProject.TextBox> boxes = state.getProject().getTextBoxes();
        for (int i = boxes.size() - 1; i >= 0; i--) {
            DmProject.TextBox box = boxes.get(i);
            if (worldX >= box.getX() && worldX <= box.getX() + box.getWidth()
                    && worldY >= box.getY() && worldY <= box.getY() + box.getHeight()) {
                return box;
            }
        }
        return null;
    }

    /** Handle order: NW, N, NE, E, SE, S, SW, W. */
    double[] textHandlePosition(DmProject.TextBox box, int handle) {
        double left = box.getX();
        double top = box.getY();
        double right = left + box.getWidth();
        double bottom = top + box.getHeight();
        double midX = (left + right) / 2.0;
        double midY = (top + bottom) / 2.0;
        return switch (handle) {
            case 0 -> new double[]{left, top};
            case 1 -> new double[]{midX, top};
            case 2 -> new double[]{right, top};
            case 3 -> new double[]{right, midY};
            case 4 -> new double[]{right, bottom};
            case 5 -> new double[]{midX, bottom};
            case 6 -> new double[]{left, bottom};
            default -> new double[]{left, midY};
        };
    }

    void rotateTexts(int steps) {
        int turns = TextBoxGeometry.normalize(CanvasMapRenderer.getTextQuarterTurns() + steps);
        CanvasMapRenderer.setTextQuarterTurns(turns);
        preferences.putInt(PREF_TEXT_ROTATION, turns * 90);
        reporter.status("Text boxes rotated to " + turns * 90 + "° on the player view.");
    }

    int pickTextHandle(DmProject.TextBox box, double worldX, double worldY, double zoom) {
        double reach = Tuning.TEXT_HANDLE_RADIUS.get() / Math.max(0.01, zoom);
        int best = -1;
        double bestDistance = reach;
        for (int handle = 0; handle < TEXT_HANDLE_COUNT; handle++) {
            double[] p = textHandlePosition(box, handle);
            double d = EditorMath.distance(worldX, worldY, p[0], p[1]);
            if (d <= bestDistance) {
                bestDistance = d;
                best = handle;
            }
        }
        return best;
    }

    Cursor textResizeCursor(int handle) {
        return switch (handle) {
            case 0 -> Cursor.NW_RESIZE;
            case 1 -> Cursor.N_RESIZE;
            case 2 -> Cursor.NE_RESIZE;
            case 3 -> Cursor.E_RESIZE;
            case 4 -> Cursor.SE_RESIZE;
            case 5 -> Cursor.S_RESIZE;
            case 6 -> Cursor.SW_RESIZE;
            default -> Cursor.W_RESIZE;
        };
    }

    void resizeText(DmProject.TextBox box, DmProject.TextBox original, int handle, double worldX, double worldY) {
        boolean moveLeft = handle == 0 || handle == 6 || handle == 7;
        boolean moveRight = handle == 2 || handle == 3 || handle == 4;
        boolean moveTop = handle == 0 || handle == 1 || handle == 2;
        boolean moveBottom = handle == 4 || handle == 5 || handle == 6;
        double left = original.getX();
        double top = original.getY();
        double right = left + original.getWidth();
        double bottom = top + original.getHeight();
        if (moveLeft) {
            left = Math.min(worldX, right - Tuning.TEXT_MIN_BOX.get());
        }
        if (moveRight) {
            right = Math.max(worldX, left + Tuning.TEXT_MIN_BOX.get());
        }
        if (moveTop) {
            top = Math.min(worldY, bottom - Tuning.TEXT_MIN_BOX.get());
        }
        if (moveBottom) {
            bottom = Math.max(worldY, top + Tuning.TEXT_MIN_BOX.get());
        }
        box.setAutoSize(false);
        box.setX(left);
        box.setY(top);
        box.setWidth(right - left);
        box.setHeight(bottom - top);
        box.recenterRoomLabel();
    }

    boolean pressTextWithSelectTool(double worldX, double worldY, double zoom, int clickCount) {
        if (!state.getProject().isTextLayerVisible()) {
            return false;
        }
        DmProject.TextBox selected = findTextBox(state.getSelectedTextId());
        if (selected != null) {
            int handle = pickTextHandle(selected, worldX, worldY, zoom);
            if (handle >= 0) {
                resizingTextHandle = handle;
                textDragBefore = cloneText(selected);
                return true;
            }
        }
        DmProject.TextBox hit = pickTextBox(worldX, worldY);
        if (hit == null) {
            return false;
        }
        state.setSelectedTextId(hit.getId());
        state.setSelectedOverlayId(null);
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        syncTextControls(hit);
        if (clickCount >= 2) {
            beginTextEdit(hit, false);
            return true;
        }
        draggingText = true;
        textDragBefore = cloneText(hit);
        textLastX = worldX;
        textLastY = worldY;
        return true;
    }

    void pressWithTextTool(double worldX, double worldY) {
        DmProject.TextBox hit = pickTextBox(worldX, worldY);
        state.setSelectedOverlayId(null);
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        if (hit != null) {
            state.setSelectedTextId(hit.getId());
            syncTextControls(hit);
            beginTextEdit(hit, false);
            return;
        }
        DmProject.TextBox box = DmProject.TextBox.builder()
                .id("text-" + UUID.randomUUID())
                .x(worldX)
                .y(worldY)
                .backgroundColor(toRgba(textControls.backgroundPicker.getValue()))
                .borderColor(toRgba(textControls.borderPicker.getValue()))
                .build();
        textStartX = worldX;
        textStartY = worldY;
        state.getProject().getTextBoxes().add(box);
        state.setSelectedTextId(box.getId());
        draftText = box;
    }

    void placeRoomLabel(double worldX, double worldY) {
        if (!state.getProject().isTextLayerVisible()) {
            setTextLayerVisible(true);
        }
        RoomFillService.Result room = host.roomAt(worldX, worldY);
        FogMask mask = state.getProject().getFog().getMask();
        double[] position = mask == null ? new double[]{worldX, worldY}
                : RoomFillService.labelPosition(mask, host.roomBarrier(), room, worldX, worldY);
        DmProject.TextBox box = DmProject.TextBox.builder()
                .id("text-" + UUID.randomUUID()).x(position[0]).y(position[1])
                .roomLabel(true).playerVisible(false).autoSize(true)
                .roomLabelAnchored(true).roomLabelCenterX(position[0]).roomLabelCenterY(position[1])
                .backgroundColor(Tuning.ROOM_LABEL_BACKGROUND_COLOR.get())
                .borderColor(Tuning.ROOM_LABEL_BORDER_COLOR.get()).build();
        state.getProject().getTextBoxes().add(box);
        state.setSelectedTextId(box.getId());
        state.setSelectedOverlayId(null);
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        syncTextControls(box);
        syncTextStyleControls(TextEditing.clampFontSize(Tuning.ROOM_LABEL_FONT_SIZE.get()), Tuning.ROOM_LABEL_TEXT_COLOR.get());
        beginTextEdit(box, true);
        host.updateSelectionControls();
    }

    void updateTextDraft(double worldX, double worldY) {
        DmProject.TextBox box = draftText;
        box.setX(Math.min(textStartX, worldX));
        box.setY(Math.min(textStartY, worldY));
        box.setWidth(Math.abs(worldX - textStartX));
        box.setHeight(Math.abs(worldY - textStartY));
    }

    void finishTextDraft() {
        DmProject.TextBox box = draftText;
        draftText = null;
        double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
        if (box.getWidth() < 30 && box.getHeight() < 30) {
            box.setX(textStartX);
            box.setY(textStartY);
            box.setAutoSize(true);
            fitTextBox(box);
        } else {
            box.setWidth(Math.max(Tuning.TEXT_MIN_BOX.get(), box.getWidth()));
            box.setHeight(Math.max(Tuning.TEXT_MIN_BOX.get(), box.getHeight()));
        }
        beginTextEdit(box, true);
    }

    void beginTextEdit(DmProject.TextBox box, boolean isNew) {
        commitTextEdit();
        host.clearRoomPreview();
        pointer.geometryPreviewHover = false;
        editingTextId = box.getId();
        editingTextIsNew = isNew;
        editingTextBefore = isNew ? null : cloneText(box);
        state.setSelectedTextId(box.getId());
        renderer.setEditingTextBoxId(box.getId());
        textEditor.setBoxColors(box.getBackgroundColor(), box.getBorderColor());
        int typingSize = isNew && box.isRoomLabel() ? Tuning.ROOM_LABEL_FONT_SIZE.get() : textControls.sizeSpinner.getValue();
        textEditor.show(box.getRuns(), typingSize, OverlayEditing.toHex(textControls.colorPicker.getValue()));
        if (box.isAutoSize()) {
            fitTextBox(box);
        }
        controlsSync.active = true;
        try {
            textControls.autoSizeToggle.setSelected(box.isAutoSize());
            textControls.playerToggle.setSelected(box.isPlayerVisible());
        } finally {
            controlsSync.active = false;
        }
        host.updateSelectionControls();
        updateTextEditorPlacement();
        syncTextStyleControls(textEditor.typingSize(), textEditor.typingColor());
        reporter.status("Editing text — Esc or click outside to finish. Change size and color with the Text controls.");
    }

    /** Writes the editor content into its box, records one undo step, and closes the editor. */
    void commitTextEdit() {
        if (editingTextId == null) {
            return;
        }
        host.clearRoomPreview();
        pointer.geometryPreviewHover = false;
        String id = editingTextId;
        boolean isNew = editingTextIsNew;
        DmProject.TextBox before = editingTextBefore;
        List<DmProject.TextRun> runs = textEditor.runs();
        editingTextId = null;
        editingTextBefore = null;
        editingTextIsNew = false;
        textEditor.hide();
        renderer.setEditingTextBoxId(null);
        if (view.dmCanvas != null) {
            view.dmCanvas.requestFocus();
        }
        DmProject.TextBox box = findTextBox(id);
        if (box == null) {
            return;
        }
        box.setRuns(runs);
        if (isNew) {
            if (runs.isEmpty()) {
                state.getProject().getTextBoxes().remove(box);
                state.setSelectedTextId(null);
            } else {
                recordTextChange("Add text", id, null, cloneText(box));
                rememberTextSettings();
            }
        } else if (before != null && !before.equals(box)) {
            recordTextChange("Edit text", id, before, cloneText(box));
        }
    }

    void updateTextEditorPlacement() {
        if (editingTextId == null) {
            return;
        }
        DmProject.TextBox box = findTextBox(editingTextId);
        if (box == null) {
            editingTextId = null;
            textEditor.hide();
            renderer.setEditingTextBoxId(null);
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        textEditor.place(
                renderer.worldToScreenX(box.getX(), view.dmCanvas.getWidth(), camera),
                renderer.worldToScreenY(box.getY(), view.dmCanvas.getHeight(), camera),
                box.getWidth(), box.getHeight(), camera.getZoom());
    }

    void deleteSelectedText() {
        DmProject.TextBox box = findTextBox(state.getSelectedTextId());
        if (box == null) {
            return;
        }
        commitTextEdit();
        DmProject.TextBox before = cloneText(box);
        applyTextState(box.getId(), null);
        recordTextChange("Delete text", before.getId(), before, null);
        reporter.status("Deleted text box.");
    }

    void setTextLayerVisible(boolean visible) {
        commitTextEdit();
        state.getProject().setTextLayerVisible(visible);
        if (textControls.layerToggle != null && textControls.layerToggle.isSelected() != visible) {
            controlsSync.active = true;
            try {
                textControls.layerToggle.setSelected(visible);
            } finally {
                controlsSync.active = false;
            }
        }
        if (!visible) {
            state.setSelectedTextId(null);
            draggingText = false;
            resizingTextHandle = -1;
            if (state.getActiveTool() == EditorTool.TEXT) {
                host.setActiveTool(EditorTool.SELECT);
            }
        }
        host.updateCanvasCursor();
        reporter.status(visible ? "Text layer shown." : "Text layer hidden for DM and players.");
    }

    void applyTextFontSize(int size) {
        if (editingTextId != null) {
            textEditor.applyFontSize(size);
            DmProject.TextBox editing = findTextBox(editingTextId);
            if (editing != null && editing.isAutoSize()) {
                fitTextBox(editing);
                updateTextEditorPlacement();
            }
            textEditor.focus();
        } else {
            executeTextChange("Change text size", state.getSelectedTextId(),
                    box -> box.getRuns().forEach(run -> run.setFontSize(size)));
        }
        rememberTextSettings();
    }

    void applyTextColor(String color) {
        if (editingTextId != null) {
            textEditor.applyTextColor(color);
            textEditor.focus();
        } else {
            executeTextChange("Change text color", state.getSelectedTextId(),
                    box -> box.getRuns().forEach(run -> run.setColor(color)));
        }
        rememberTextSettings();
    }

    /** Background and border belong to the whole box, so they change live while editing and undo with the edit. */
    void applyTextBoxStyle(String label, Consumer<DmProject.TextBox> mutator) {
        if (editingTextId != null) {
            DmProject.TextBox box = findTextBox(editingTextId);
            if (box != null) {
                mutator.accept(box);
                textEditor.setBoxColors(box.getBackgroundColor(), box.getBorderColor());
                textEditor.focus();
            }
        } else {
            executeTextChange(label, state.getSelectedTextId(), mutator);
        }
        rememberTextSettings();
    }

    DmProject.TextSettings currentTextSettings() {
        return DmProject.TextSettings.builder()
                .fontSize(textControls.sizeSpinner.getValue())
                .textColor(OverlayEditing.toHex(textControls.colorPicker.getValue()))
                .backgroundColor(toRgba(textControls.backgroundPicker.getValue()))
                .borderColor(toRgba(textControls.borderPicker.getValue()))
                .build();
    }

    /** Stores the current text settings as this map's last used ones and as the global fallback. */
    void rememberTextSettings() {
        DmProject.TextBox selected = findTextBox(editingTextId != null ? editingTextId : state.getSelectedTextId());
        if (selected != null && selected.isRoomLabel()) {
            return;
        }
        DmProject.TextSettings settings = currentTextSettings();
        state.getProject().setLastTextSettings(settings);
        preferences.putInt(PREF_TEXT_FONT_SIZE, settings.getFontSize());
        preferences.put(PREF_TEXT_COLOR, settings.getTextColor());
        preferences.put(PREF_TEXT_BACKGROUND, settings.getBackgroundColor());
        preferences.put(PREF_TEXT_BORDER, settings.getBorderColor());
    }

    /** The map's own last used settings, or the globally last used ones when the map has none yet. */
    void loadTextSettingsIntoControls() {
        DmProject.TextSettings settings = state.getProject().getLastTextSettings();
        if (settings == null) {
            settings = DmProject.TextSettings.builder()
                    .fontSize(preferences.getInt(PREF_TEXT_FONT_SIZE, DmProject.DEFAULT_TEXT_SIZE))
                    .textColor(preferences.get(PREF_TEXT_COLOR, DmProject.DEFAULT_TEXT_COLOR))
                    .backgroundColor(preferences.get(PREF_TEXT_BACKGROUND, DmProject.DEFAULT_TEXT_BACKGROUND))
                    .borderColor(preferences.get(PREF_TEXT_BORDER, DmProject.TRANSPARENT))
                    .build();
        }
        controlsSync.active = true;
        try {
            textControls.sizeSpinner.getValueFactory().setValue(TextEditing.clampFontSize(settings.getFontSize()));
            textControls.colorPicker.setValue(CanvasMapRenderer.parseColor(settings.getTextColor()));
            textControls.backgroundPicker.setValue(CanvasMapRenderer.parseColor(settings.getBackgroundColor()));
            textControls.borderPicker.setValue(CanvasMapRenderer.parseColor(settings.getBorderColor()));
        } finally {
            controlsSync.active = false;
        }
    }

    /** Shows the selected box's style in the controls without treating it as a user change. */
    void syncTextControls(DmProject.TextBox box) {
        controlsSync.active = true;
        try {
            if (!box.getRuns().isEmpty()) {
                DmProject.TextRun last = box.getRuns().get(box.getRuns().size() - 1);
                textControls.sizeSpinner.getValueFactory().setValue(TextEditing.clampFontSize(last.getFontSize()));
                textControls.colorPicker.setValue(CanvasMapRenderer.parseColor(last.getColor()));
            }
            textControls.backgroundPicker.setValue(CanvasMapRenderer.parseColor(box.getBackgroundColor()));
            textControls.borderPicker.setValue(CanvasMapRenderer.parseColor(box.getBorderColor()));
            textControls.autoSizeToggle.setSelected(box.isAutoSize());
            textControls.playerToggle.setSelected(box.isPlayerVisible());
        } finally {
            controlsSync.active = false;
        }
        host.updateSelectionControls();
    }

    void syncTextStyleControls(int size, String color) {
        controlsSync.active = true;
        try {
            textControls.sizeSpinner.getValueFactory().setValue(TextEditing.clampFontSize(size));
            textControls.colorPicker.setValue(CanvasMapRenderer.parseColor(color));
        } finally {
            controlsSync.active = false;
        }
    }

    void drawTextSelection(GraphicsContext gc) {
        DmProject.TextBox box = findTextBox(state.getSelectedTextId());
        if (box == null || !state.getProject().isTextLayerVisible() || box.getId().equals(editingTextId)) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = view.dmFogCanvas.getWidth();
        double h = view.dmFogCanvas.getHeight();
        double x = renderer.worldToScreenX(box.getX(), w, camera);
        double y = renderer.worldToScreenY(box.getY(), h, camera);
        gc.setStroke(Color.YELLOW);
        gc.setLineWidth(1.5);
        gc.setLineDashes(8, 6);
        gc.strokeRect(x, y, box.getWidth() * camera.getZoom(), box.getHeight() * camera.getZoom());
        gc.setLineDashes((double[]) null);
        if (draftText != null) {
            return;
        }
        gc.setFill(Color.YELLOW);
        for (int handle = 0; handle < TEXT_HANDLE_COUNT; handle++) {
            double[] p = textHandlePosition(box, handle);
            gc.fillRect(renderer.worldToScreenX(p[0], w, camera) - 5, renderer.worldToScreenY(p[1], h, camera) - 5, 10, 10);
        }
    }

    static String toRgba(Color color) {
        return String.format(Locale.ROOT, "#%02X%02X%02X%02X",
                (int) Math.round(color.getRed() * 255),
                (int) Math.round(color.getGreen() * 255),
                (int) Math.round(color.getBlue() * 255),
                (int) Math.round(color.getOpacity() * 255));
    }

    /** Moves or resizes the selected text box while it is dragged; false when no text drag runs. */
    boolean dragText(double worldX, double worldY) {
        if (draggingText) {
            DmProject.TextBox moving = findTextBox(state.getSelectedTextId());
            if (moving != null) {
                if (!EditorMath.same(worldX, textLastX) || !EditorMath.same(worldY, textLastY)) {
                    moving.setRoomLabelAnchored(false);
                }
                moving.setX(moving.getX() + worldX - textLastX);
                moving.setY(moving.getY() + worldY - textLastY);
            }
            textLastX = worldX;
            textLastY = worldY;
            return true;
        }
        if (resizingTextHandle >= 0) {
            DmProject.TextBox resizing = findTextBox(state.getSelectedTextId());
            if (resizing != null && textDragBefore != null) {
                resizeText(resizing, textDragBefore, resizingTextHandle, worldX, worldY);
            }
            return true;
        }
        return false;
    }

    /** Records a finished move or resize of the selected text box; false when no text drag ran. */
    boolean finishTextDrag() {
        if (!draggingText && resizingTextHandle < 0) {
            return false;
        }
        DmProject.TextBox changed = findTextBox(state.getSelectedTextId());
        if (changed != null && textDragBefore != null && !textDragBefore.equals(changed)) {
            recordTextChange(draggingText ? "Move text" : "Resize text", changed.getId(), textDragBefore, cloneText(changed));
        }
        draggingText = false;
        resizingTextHandle = -1;
        textDragBefore = null;
        return true;
    }
}
