package dmmt.ui;

import dmmt.model.DmProject;
import dmmt.online.Campaign;
import dmmt.render.TokenArt;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;

/** Actor portraits of the party list and strip: the actor's token art with a ring showing whether it is on the map. */
final class ActorAvatar {
    private static final Color RING = Color.web("#e8a33d");
    private static final Color RING_IDLE = Color.web("#5b6270");
    private static final Color SURFACE = Color.web("#1d2025");

    private ActorAvatar() {
    }

    /** The owner's colour, or a neutral grey for unassigned actors and malformed colours. */
    static Color ownerColor(Campaign.Player owner) {
        if (owner != null && owner.getColor() != null) {
            try {
                return Color.web(owner.getColor());
            } catch (IllegalArgumentException ignored) {
                // Keep a neutral owner indicator for malformed colours.
            }
        }
        return Color.web("#6b7280");
    }

    /**
     * Draws the actor's portrait filling the canvas: a solid ring with a dot when the actor is placed on the map, a
     * dashed idle ring otherwise. {@code artwork} is the URI of the actor's artwork, {@code null} for none.
     */
    static void draw(Canvas canvas, Campaign.Actor actor, boolean placed, String artwork) {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double size = canvas.getWidth();
        gc.clearRect(0, 0, size, size);
        drawArt(gc, actor, artwork, size, size - 8);
        gc.setLineWidth(2);
        gc.setStroke(placed ? RING : RING_IDLE);
        gc.setLineDashes(placed ? new double[0] : new double[]{3.5, 2.5});
        gc.strokeOval(2, 2, size - 4, size - 4);
        gc.setLineDashes(new double[0]);
        if (placed) {
            gc.setFill(RING);
            gc.fillOval(size - 12, size - 12, 10, 10);
            gc.setStroke(SURFACE);
            gc.setLineWidth(1.5);
            gc.strokeOval(size - 12, size - 12, 10, 10);
        }
    }

    /** Draws only the actor's token art filling the canvas, without a ring (pickers such as the Effects window). */
    static void drawPortrait(Canvas canvas, Campaign.Actor actor, String artwork) {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double size = canvas.getWidth();
        gc.clearRect(0, 0, size, size);
        drawArt(gc, actor, artwork, size, size);
    }

    private static void drawArt(GraphicsContext gc, Campaign.Actor actor, String artwork, double size, double diameter) {
        DmProject.TokenDefinition definition = DmProject.TokenDefinition.builder()
                .id("actor:" + actor.getId()).name(actor.getName()).build();
        if (artwork != null) {
            definition.setImage(artwork);
        }
        if (actor.getTokenArtwork() != null) {
            definition.setBorder(false);
            definition.setColor(actor.getTokenArtwork().getColor());
        }
        try {
            TokenArt.draw(gc, definition, size / 2, size / 2, diameter);
        } catch (RuntimeException ex) {
            definition.setImage(null);
            TokenArt.draw(gc, definition, size / 2, size / 2, diameter);
        }
    }
}
