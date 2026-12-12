package dmmt.ui;

import dmmt.model.DmProject;
import dmmt.render.TokenArt;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.function.Supplier;

/**
 * The full statblock of an Encounter library environment, with its artwork, in its own window like the adversary
 * statblock. {@code artwork} decides whether the artwork is shown (only the library window does).
 */
public final class EnvironmentStatblockWindow {
    private final Stage stage = new Stage();
    private final Supplier<DmProject.TokenDefinition> definition;
    private final EnvironmentStatblock.Actions actions;
    private final boolean artwork;
    private final VBox content = new VBox(10);
    private final ScrollPane scroll = new ScrollPane(content);

    public EnvironmentStatblockWindow(Window owner, Supplier<DmProject.TokenDefinition> definition,
                                      EnvironmentStatblock.Actions actions, boolean artwork) {
        this.definition = definition;
        this.actions = actions;
        this.artwork = artwork;
        stage.initOwner(owner);
        stage.setTitle("Environment");
        stage.setMinWidth(440);
        stage.setWidth(560);
        stage.setHeight(760);
        content.setPadding(new Insets(16));
        content.getStyleClass().add("adversary-content");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("adversary-scroll");
        Scene scene = new Scene(scroll);
        var stylesheet = EnvironmentStatblockWindow.class.getResource("/dmmt/ui/dark.css");
        if (stylesheet != null) scene.getStylesheets().add(stylesheet.toExternalForm());
        stage.setScene(scene);
        refresh();
        stage.show();
    }

    public void focus() {
        stage.toFront();
        stage.requestFocus();
    }

    public boolean isShowing() {
        return stage.isShowing();
    }

    public void close() {
        stage.close();
    }

    /** Rebuilds the statblock, or closes the window when the library entry is gone. */
    public void refresh() {
        DmProject.TokenDefinition current = definition.get();
        if (current == null || current.getEnvironment() == null) {
            stage.close();
            return;
        }
        String name = current.getName() == null || current.getName().isBlank()
                ? current.getEnvironment().getName() : current.getName().trim();
        stage.setTitle(name);
        double position = scroll.getVvalue();
        content.getChildren().clear();
        EnvironmentStatblock.full(content, current.getEnvironment(), name, artwork ? artwork(current) : null, actions,
                () -> stage);
        Platform.runLater(() -> scroll.setVvalue(position));
    }

    private static Image artwork(DmProject.TokenDefinition definition) {
        String reference = definition.getSourceImage() != null ? definition.getSourceImage() : definition.getImage();
        if (reference == null) return null;
        try {
            return TokenArt.decode(reference);
        } catch (RuntimeException error) {
            return null;
        }
    }
}
