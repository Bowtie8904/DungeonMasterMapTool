package dmmt.render;

import javafx.scene.canvas.Canvas;

import java.util.Objects;

/** Remembers what a layer canvas shows (a key of its inputs and whether it holds anything) so it is redrawn only on change. */
final class LayerCache {
    boolean hasContent;
    Canvas canvas;
    Object key;
    boolean active;
    boolean valid;
    long redraws;

    void bind(Canvas target) {
        if (canvas != target) {
            canvas = target;
            valid = false;
        }
    }

    boolean matches(Object candidate, boolean candidateActive) {
        return valid && active == candidateActive && Objects.equals(key, candidate);
    }

    void update(Object candidate, boolean candidateActive) {
        key = candidate;
        active = candidateActive;
        valid = true;
        redraws++;
    }
}
