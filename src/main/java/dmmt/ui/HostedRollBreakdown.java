package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.fx.Icons;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;

/**
 * A chat roll breakdown shown as a JavaFX popup beside a roll of the DM chat page in its WebView, reported through the bridge
 * ({@code dmChatHost.showBreakdown}). It stays open until the page hides it (a second click, Escape, a click elsewhere) or the
 * chat goes away; Escape in the popup closes it and tells the page ({@code onClosed}). Placement and look are the source
 * preview's ({@link HostedSourcePreview}). Hovering a row with its own source shows that source in the chat's source preview
 * popup, beside the row; never as a JavaFX tooltip installed in this popup (a tooltip nested in a tooltip popup froze the app).
 */
final class HostedRollBreakdown {
    record Row(String label, List<String> lines, String value, boolean negative, boolean note, boolean total,
               HostedSourcePreview.Content source) { }

    record Content(String title, String total, String formula, List<Row> rows) { }

    private final Node owner;
    private final Runnable onClosed;
    private final HostedSourcePreview rowPreview;
    private final Tooltip tooltip = Icons.tooltip("");

    /**
     * @param owner    the node whose window owns the popup (the chat's WebView, docked or popped out)
     * @param onClosed runs when the popup closes itself (Escape), so the page clears its open roll
     * @param rowPreview the chat's source preview popup, which shows a hovered row's source
     */
    HostedRollBreakdown(Node owner, Runnable onClosed, HostedSourcePreview rowPreview) {
        this.owner = owner;
        this.onClosed = onClosed;
        this.rowPreview = rowPreview;
        tooltip.setMaxWidth(Region.USE_PREF_SIZE);
        tooltip.setAutoHide(false);
        tooltip.getStyleClass().add("source-preview-tooltip");
        tooltip.getScene().getStylesheets().add(Icons.STYLESHEET);
        Icons.prepareSourcePreview(tooltip);
        tooltip.getScene().getRoot().addEventHandler(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                hideNow();
                onClosed.run();
                event.consume();
            }
        });
    }

    /** Shows {@code content} beside {@code roll} (screen coordinates) at once, replacing what it showed. */
    void show(Content content, Bounds roll) {
        if (owner.getScene() == null || owner.getScene().getWindow() == null || !owner.getScene().getWindow().isShowing()) return;
        Icons.showSourcePreview(owner, roll, view(content), tooltip);
    }

    void hideNow() {
        rowPreview.hideNow();
        tooltip.hide();
    }

    boolean isShowing() { return tooltip.isShowing(); }

    Tooltip tooltip() { return tooltip; }

    /** Reads a page {@code RollBreakdownRequest} (web/src/chat.ts) without its bounds. */
    static Content parse(JsonNode request) {
        List<Row> rows = new ArrayList<>();
        for (JsonNode row : request.path("rows")) {
            List<String> lines = new ArrayList<>();
            for (JsonNode line : row.path("lines")) lines.add(line.asText(""));
            JsonNode source = row.path("source");
            rows.add(new Row(row.path("label").asText(""), lines, row.path("value").asText(""), row.path("negative").asBoolean(),
                    row.path("note").asBoolean(), row.path("total").asBoolean(),
                    source.isObject() ? new HostedSourcePreview.Content(source.path("source").asText(""), source.path("name").asText(""),
                            source.path("text").asText(""), null, null) : null));
        }
        return new Content(request.path("title").asText(""), request.path("total").asText(""),
                request.path("formula").asText(null), rows);
    }

    private VBox view(Content content) {
        Label title = label(content.title(), "roll-breakdown-title");
        HBox.setHgrow(title, Priority.ALWAYS);
        title.setMaxWidth(Double.MAX_VALUE);
        HBox head = new HBox(10, title, label(content.total(), "roll-breakdown-sum"));
        VBox view = new VBox(4, head);
        if (content.formula() != null && !content.formula().isBlank()) view.getChildren().add(label(content.formula(), "roll-breakdown-formula"));
        for (Row row : content.rows()) view.getChildren().add(row(row));
        view.getStyleClass().addAll("source-preview", "roll-breakdown");
        return view;
    }

    private Node row(Row row) {
        if (row.note()) return label(row.label() + ": " + row.value(), "roll-breakdown-note");
        VBox left = new VBox(1, label(row.label(), row.source() == null ? "roll-breakdown-label" : "roll-breakdown-label-source"));
        for (String line : row.lines()) left.getChildren().add(label(line, "roll-breakdown-line"));
        HBox.setHgrow(left, Priority.ALWAYS);
        left.setMaxWidth(Double.MAX_VALUE);
        Label value = label(row.value(), row.negative() ? "roll-breakdown-value-negative" : "roll-breakdown-value");
        HBox line = new HBox(12, left, value);
        line.getStyleClass().add(row.total() ? "roll-breakdown-total" : "roll-breakdown-row");
        if (row.source() != null) {
            line.addEventHandler(MouseEvent.MOUSE_ENTERED, event -> {
                Bounds bounds = line.localToScreen(line.getBoundsInLocal());
                if (bounds != null) rowPreview.show(row.source(), bounds, true);
            });
            line.addEventHandler(MouseEvent.MOUSE_EXITED, event -> rowPreview.hide(false));
        }
        return line;
    }

    private static Label label(String text, String styleClass) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        label.getStyleClass().add(styleClass);
        return label;
    }
}
