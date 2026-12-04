package dmmt.handout;

import javafx.scene.image.Image;

import java.util.List;

/**
 * What the handout window shows: its images, rotation, mirroring, whether it is shown to the players and, when only
 * some images are shown, their indexes. DM Link sends it between host and client.
 */
public record HandoutSnapshot(List<Image> images, int rotation, boolean mirrored, boolean shown, List<Integer> showOnly) {
    public HandoutSnapshot {
        images = List.copyOf(images);
        showOnly = showOnly == null ? null : List.copyOf(showOnly);
    }
}
