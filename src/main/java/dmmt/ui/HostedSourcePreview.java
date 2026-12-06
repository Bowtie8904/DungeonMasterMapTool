package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.model.Tuning;
import javafx.animation.PauseTransition;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A chat source preview (feature, item or ability text) shown as a JavaFX popup beside a row that JavaFX cannot see: a
 * row of the DM chat page in its WebView, reported through the bridge ({@code dmChatHost.showPreview}). Look, placement
 * ({@link Icons#showSourcePreview}: beside the row, to the left of a chat at the screen's right edge), show delay
 * ({@code ui.tooltipDelayMs}), 150 ms hide delay, staying open while the pointer is on the popup, and Escape are the
 * native chat's ({@link Icons#sourcePreview}).
 */
final class HostedSourcePreview {
    /** What the page sends: the source text, an optional last muted line ({@code hint}) and the hovered row. */
    record Content(String source, String name, String text, String detail, String hint) { }

    private static final Pattern MARKDOWN_INLINE = Pattern.compile(
            "\\*\\*\\*(.+?)\\*\\*\\*|\\*\\*(.+?)\\*\\*(?!\\*)|\\*(.+?)\\*|(?<![\\w])_(.+?)_(?![\\w])");

    private final Node owner;
    private final Tooltip tooltip = Icons.tooltip("");
    private final PauseTransition showDelay = new PauseTransition(Duration.millis(Tuning.TOOLTIP_DELAY_MS.get()));
    private final PauseTransition hideDelay = new PauseTransition(Duration.millis(150));
    private Runnable pending;

    /** @param owner the node whose window owns the popup (the chat's WebView, docked or popped out) */
    HostedSourcePreview(Node owner) {
        this.owner = owner;
        tooltip.setMaxWidth(Region.USE_PREF_SIZE);
        tooltip.getStyleClass().add("source-preview-tooltip");
        tooltip.getScene().getStylesheets().add(Icons.STYLESHEET);
        Icons.prepareSourcePreview(tooltip);
        showDelay.setOnFinished(event -> showPending());
        hideDelay.setOnFinished(event -> hideNow());
        tooltip.getScene().getRoot().addEventHandler(MouseEvent.MOUSE_ENTERED, event -> hideDelay.stop());
        tooltip.getScene().getRoot().addEventHandler(MouseEvent.MOUSE_EXITED, event -> hideDelay.playFromStart());
        tooltip.getScene().getRoot().addEventHandler(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                hideNow();
                event.consume();
            }
        });
    }

    /**
     * Shows {@code content} beside {@code row} (screen coordinates) after the tooltip delay; at once for keyboard focus or
     * when a preview is already open (the pointer moved to the next row).
     */
    void show(Content content, Bounds row, boolean immediate) {
        hideDelay.stop();
        pending = () -> {
            if (owner.getScene() == null || owner.getScene().getWindow() == null || !owner.getScene().getWindow().isShowing())
                return;
            Icons.showSourcePreview(owner, row, view(content), tooltip);
        };
        if (immediate || tooltip.isShowing()) {
            showDelay.stop();
            showPending();
        } else {
            showDelay.playFromStart();
        }
    }

    /** Hides at once ({@code immediate}: Escape, a click) or after 150 ms unless the pointer moves onto the popup. */
    void hide(boolean immediate) {
        showDelay.stop();
        pending = null;
        if (immediate) hideNow();
        else hideDelay.playFromStart();
    }

    void hideNow() {
        showDelay.stop();
        hideDelay.stop();
        pending = null;
        tooltip.hide();
    }

    boolean isShowing() { return tooltip.isShowing(); }

    Tooltip tooltip() { return tooltip; }

    private void showPending() {
        Runnable run = pending;
        pending = null;
        if (run != null) run.run();
    }

    private static VBox view(Content content) {
        VBox preview = new VBox(4, wrapped(content.source(), "source-preview-origin"), wrapped(content.name(), "source-preview-name"));
        if (content.detail() != null && !content.detail().isBlank())
            preview.getChildren().add(wrapped(content.detail(), "source-preview-detail"));
        preview.getChildren().add(markdown(content.text()));
        if (content.hint() != null && !content.hint().isBlank())
            preview.getChildren().add(wrapped(content.hint(), "source-preview-hint"));
        preview.getStyleClass().add("source-preview");
        return preview;
    }

    private static Label wrapped(String text, String styleClass) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        label.getStyleClass().add(styleClass);
        return label;
    }

    /** The native chat's markdown subset: bold, italic, "- " bullets, blank lines as gaps. */
    static VBox markdown(String value) {
        VBox block = new VBox(3);
        block.getStyleClass().add("source-preview-text");
        for (String line : (value == null ? "" : value).split("\\R", -1)) {
            if (line.isBlank()) {
                Region gap = new Region();
                gap.setMinHeight(4);
                block.getChildren().add(gap);
                continue;
            }
            TextFlow flow = new TextFlow();
            flow.setMinHeight(Region.USE_PREF_SIZE);
            for (Run run : runs(line.replaceFirst("^\\s*[-*] ", "• "))) {
                Text text = new Text(run.text());
                text.getStyleClass().add("source-preview-markdown");
                if (run.bold()) text.getStyleClass().add("source-preview-bold");
                if (run.italic()) text.getStyleClass().add("source-preview-italic");
                flow.getChildren().add(text);
            }
            block.getChildren().add(flow);
        }
        return block;
    }

    private record Run(String text, boolean bold, boolean italic) { }

    private static List<Run> runs(String line) {
        List<Run> runs = new ArrayList<>();
        Matcher matcher = MARKDOWN_INLINE.matcher(line);
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last) runs.add(new Run(line.substring(last, matcher.start()), false, false));
            boolean bold = matcher.group(1) != null || matcher.group(2) != null;
            boolean italic = matcher.group(1) != null || matcher.group(3) != null || matcher.group(4) != null;
            String content = matcher.group(1) != null ? matcher.group(1) : matcher.group(2) != null ? matcher.group(2)
                    : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
            for (Run nested : runs(content)) runs.add(new Run(nested.text(), bold || nested.bold(), italic || nested.italic()));
            last = matcher.end();
        }
        if (last < line.length()) runs.add(new Run(line.substring(last), false, false));
        return runs;
    }
}
