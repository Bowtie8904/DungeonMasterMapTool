package dmmt.app;

import dmmt.model.DmProject;
import dmmt.render.ImagePyramidBuilder;
import dmmt.service.WorkScheduler;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import javafx.application.Platform;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

/**
 * Adding image files to the open map as image layers. Files are queued and their sizes read one at a time in the
 * background; a map switch cancels the queue.
 * <p>Runs on the JavaFX application thread except the size reading.
 */
final class ImageLayerImport {
    private final DungeonMasterMapToolApplication app;

    final ArrayDeque<Path> pendingImageAdds = new ArrayDeque<>();

    Future<?> imageAddTask;

    long imageAddGeneration;

    ImageLayerImport(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    void addImageLayerFromFile(Path imagePath) {
        if (pendingImageAdds.size() >= 128) {
            app.status("Too many queued images. Wait for the current images to finish.");
            return;
        }
        pendingImageAdds.addLast(imagePath);
        startNextImageAdd();
    }

    void cancelImageAdds() {
        imageAddGeneration++;
        pendingImageAdds.clear();
        if (imageAddTask != null) {
            imageAddTask.cancel(true);
            imageAddTask = null;
        }
    }

    void startNextImageAdd() {
        if (imageAddTask != null || pendingImageAdds.isEmpty()) {
            return;
        }
        Path imagePath = pendingImageAdds.removeFirst();
        DmProject destination = app.state.getProject();
        long generation = imageAddGeneration;
        try {
            imageAddTask = WorkScheduler.shared().submit(WorkScheduler.Kind.IMAGE, true, () -> {
                try {
                    int[] size = ImagePyramidBuilder.requireDimensions(imagePath);
                    Platform.runLater(() -> {
                        if (generation == imageAddGeneration && app.state.getProject() == destination) {
                            imageAddTask = null;
                            applyImageLayer(imagePath, size);
                            startNextImageAdd();
                        }
                    });
                } catch (IOException | RuntimeException ex) {
                    Platform.runLater(() -> {
                        if (generation == imageAddGeneration) {
                            imageAddTask = null;
                            app.statusFailure("Could not add image: " + ex.getMessage(), ex);
                            startNextImageAdd();
                        }
                    });
                }
                return null;
            });
        } catch (RejectedExecutionException ex) {
            app.statusFailure("Could not queue image: " + ex.getMessage(), ex);
            pendingImageAdds.clear();
        }
    }

    void applyImageLayer(Path imagePath, int[] size) {
        if (app.state.getProject() == null) {
            app.state.setProject(DmProject.builder().build());
        }
        app.state.getProject().getMap().setSourceType("custom");
        if (app.imageLayers.isImageLayerLocked()) {
            app.imageLayers.setImageLayerLocked(false);
        }
        DmProject.ImageLayer layer = DmProject.ImageLayer.builder()
                .id("layer-" + UUID.randomUUID())
                .path(imagePath.toAbsolutePath().toString())
                .x(0)
                .y(0)
                .width(size[0])
                .height(size[1])
                .zIndex(app.state.getProject().getImageLayers().size())
                .build();
        app.state.getProject().getImageLayers().add(layer);
        app.groupSelection.clearGroup();
        app.state.setSelectedLayer(layer);
        app.state.setSelectedLight(null);
        app.editorHistory.execute(
                "Add image layer",
                () -> {
                    if (app.imageLayers.findLayerById(layer.getId()) == null) {
                        app.state.getProject().getImageLayers().add(ImageLayerEditing.cloneLayer(layer));
                    }
                },
                () -> app.state.getProject().getImageLayers().removeIf(l -> l.getId().equals(layer.getId()))
        );
        app.status("Added image layer: " + imagePath.getFileName());
    }

    void chooseImageLayers(Stage stage) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Add image layer");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.webp"));
        app.library.applyInitialImportDirectory(chooser);
        List<File> files = chooser.showOpenMultipleDialog(stage);
        if (files == null || files.isEmpty()) {
            return;
        }
        app.library.rememberImportDirectory(files.get(0).toPath().getParent());
        for (File file : files) {
            addImageLayerFromFile(file.toPath());
        }
    }
}
