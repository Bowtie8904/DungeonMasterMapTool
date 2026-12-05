package dmmt.app.editor;

import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

/**
 * The open map in the DM editor and what the editor has selected on it. The application and its editing parts share
 * one instance instead of reaching into each other's fields.
 *
 * <p>Everything is read and written on the JavaFX application thread, except {@link #isIoBusy()}, which background
 * work and the local API threads read.
 */
@Getter
@Setter
public final class EditorState {
    /** The open map; {@code null} only before the application has started. */
    private DmProject project;
    /** The file of the open map, or of the open level of a multilevel map; {@code null} for an unsaved new map. */
    private Path projectFile;
    /** Manifest of the open multilevel map ({@code projectFile} is then the open level's file), else {@code null}. */
    private Path multiLevelFile;
    private MultiLevelManifest multiLevelManifest;
    private String currentLevelId;
    private EditorTool activeTool = EditorTool.SELECT;

    private String selectedTokenId;
    private DmProject.ImageLayer selectedLayer;
    private DmProject.LightSource selectedLight;
    private String selectedOverlayId;
    private String selectedTextId;
    private String selectedMeasurementId;
    /**
     * Multi-selection: keys like "light:id", "text:id", "overlay:id", "layer:id". Replaces the single selection while
     * non-empty.
     */
    @Setter(AccessLevel.NONE)
    private final Set<String> groupKeys = new LinkedHashSet<>();

    /** True while a map load, save or library operation runs in the background; edits and API actions wait. */
    private volatile boolean ioBusy;
}
