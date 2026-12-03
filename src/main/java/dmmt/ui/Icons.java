package dmmt.ui;

import dmmt.api.ControlTooltips;
import dmmt.service.Tuning;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Dimension2D;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.scene.Cursor;
import javafx.scene.ImageCursor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Control;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.effect.BlurType;
import javafx.scene.effect.DropShadow;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Screen;
import javafx.util.Duration;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Factory helpers for the dark, icon-based UI: icons, icon buttons, tooltips and icon cursors.
 */
public final class Icons {

    public static final String STYLESHEET = Icons.class.getResource("/dmmt/ui/dark.css").toExternalForm();

    private static final Map<String, Cursor> CURSOR_CACHE = new HashMap<>();
    private static final Map<String, Image> IMAGE_CACHE = new HashMap<>();
    private static List<Image> playerWindowIcons;
    private static final double TOOLTIP_CURSOR_GAP = 4;
    private static final Object CONTROL_TOOLTIP = new Object();

    private Icons() {
    }

    public static List<Image> playerWindowIcons() {
        if (playerWindowIcons == null) {
            playerWindowIcons = java.util.stream.IntStream.of(16, 24, 32, 48, 64, 128, 256)
                    .mapToObj(Icons::playerWindowIcon)
                    .toList();
        }
        return playerWindowIcons;
    }

    private static Image playerWindowIcon(int size) {
        Canvas canvas = new Canvas(size, size);
        GraphicsContext graphics = canvas.getGraphicsContext2D();
        graphics.scale(size / 32.0, size / 32.0);
        graphics.setFill(Color.web("#22D3EE"));
        graphics.fillRoundRect(2, 4, 28, 21, 4, 4);
        graphics.fillRect(14, 24, 4, 4);
        graphics.fillRoundRect(8, 28, 16, 2, 2, 2);
        graphics.setFill(Color.web("#082F49"));
        graphics.fillRoundRect(4, 6, 24, 17, 2, 2);
        graphics.setFill(Color.web("#ECFEFF"));
        graphics.beginPath();
        graphics.moveTo(6, 14.5);
        graphics.bezierCurveTo(11, 7, 21, 7, 26, 14.5);
        graphics.bezierCurveTo(21, 22, 11, 22, 6, 14.5);
        graphics.closePath();
        graphics.fill();
        graphics.setFill(Color.web("#22D3EE"));
        graphics.fillOval(11, 9.5, 10, 10);
        graphics.setFill(Color.web("#082F49"));
        graphics.fillOval(13.5, 12, 5, 5);
        SnapshotParameters parameters = new SnapshotParameters();
        parameters.setFill(Color.TRANSPARENT);
        return canvas.snapshot(parameters, null);
    }

    public static FontIcon icon(Ikon ikon) {
        return new FontIcon(ikon);
    }

    public static FontIcon icon(Ikon ikon, int size, String... styleClasses) {
        FontIcon icon = new FontIcon(ikon);
        icon.setIconSize(size);
        icon.getStyleClass().addAll(styleClasses);
        return icon;
    }

    public static Button button(Ikon ikon, String tooltip, Runnable action) {
        Button button = new Button();
        button.setGraphic(icon(ikon));
        button.getStyleClass().add("icon-button");
        button.setFocusTraversable(false);
        tooltip(button, tooltip);
        if (action != null) {
            button.setOnAction(event -> action.run());
        }
        return button;
    }

    public static ToggleButton toggle(Ikon ikon, String tooltip) {
        ToggleButton button = new ToggleButton();
        button.setGraphic(icon(ikon));
        button.getStyleClass().add("icon-toggle");
        button.setFocusTraversable(false);
        tooltip(button, tooltip);
        return button;
    }

    public static void tooltip(Control control, String text) {
        control.setAccessibleText(ControlTooltips.text(control, text));
        if (control.getProperties().containsKey(CONTROL_TOOLTIP)) {
            return;
        }
        Tooltip tooltip = tooltip(control.getAccessibleText());
        tooltip.textProperty().bind(control.accessibleTextProperty());
        control.getProperties().put(CONTROL_TOOLTIP, tooltip);
        // The tooltip is shown by hand below, so it never reaches the node's tooltip property. Mirroring it into
        // the accessible text keeps the label readable for screen readers and for API discovery.
        PauseTransition delay = new PauseTransition(Duration.millis(Tuning.TOOLTIP_DELAY_MS.get()));
        PauseTransition duration = new PauseTransition(Duration.seconds(Tuning.TOOLTIP_DURATION_SECONDS.get()));
        duration.setOnFinished(event -> tooltip.hide());
        delay.setOnFinished(event -> {
            if (!control.isHover() || control.getScene() == null) {
                return;
            }
            Bounds bounds = control.localToScreen(control.getBoundsInLocal());
            if (bounds == null) {
                return;
            }
            tooltip.show(control, bounds.getMinX(), bounds.getMaxY() + TOOLTIP_CURSOR_GAP);
            Platform.runLater(() -> placeBesideControl(tooltip, bounds));
            duration.playFromStart();
        });
        Runnable hide = () -> {
            delay.stop();
            duration.stop();
            tooltip.hide();
        };
        control.addEventHandler(MouseEvent.MOUSE_ENTERED, event -> delay.playFromStart());
        control.addEventHandler(MouseEvent.MOUSE_EXITED, event -> hide.run());
        control.addEventHandler(MouseEvent.MOUSE_PRESSED, event -> hide.run());
    }

    public static Tooltip tooltip(String text) {
        Tooltip tooltip = new Tooltip(text);
        tooltip.setShowDelay(Duration.millis(Tuning.TOOLTIP_DELAY_MS.get()));
        tooltip.setShowDuration(Duration.seconds(Tuning.TOOLTIP_DURATION_SECONDS.get()));
        tooltip.setWrapText(true);
        tooltip.setMaxWidth(300);
        return tooltip;
    }

    static void sourcePreview(Node row, Region preview, Tooltip tooltip) {
        prepareSourcePreview(tooltip);
        PauseTransition showDelay = new PauseTransition(tooltip.getShowDelay());
        PauseTransition hideDelay = new PauseTransition(Duration.millis(150));
        hideDelay.setOnFinished(event -> tooltip.hide());
        Runnable hide = () -> {
            showDelay.stop();
            hideDelay.stop();
            tooltip.hide();
        };
        Runnable show = () -> {
            Bounds bounds = row.localToScreen(row.getBoundsInLocal());
            if (bounds == null || row.getScene() == null) return;
            showSourcePreview(row, bounds, preview, tooltip);
        };
        showDelay.setOnFinished(event -> {
            if (row.isHover()) show.run();
        });
        row.addEventHandler(MouseEvent.MOUSE_ENTERED, event -> {
            hideDelay.stop();
            if (!tooltip.isShowing()) showDelay.playFromStart();
        });
        row.addEventHandler(MouseEvent.MOUSE_EXITED, event -> {
            showDelay.stop();
            hideDelay.playFromStart();
        });
        row.addEventHandler(MouseEvent.MOUSE_PRESSED, event -> hide.run());
        tooltip.getScene().getRoot().addEventHandler(MouseEvent.MOUSE_ENTERED, event -> hideDelay.stop());
        tooltip.getScene().getRoot().addEventHandler(MouseEvent.MOUSE_EXITED, event -> hideDelay.playFromStart());
        row.focusedProperty().addListener((observable, previous, focused) -> {
            if (focused) {
                showDelay.stop();
                hideDelay.stop();
                show.run();
            } else if (!row.isHover()) hideDelay.playFromStart();
        });
        row.sceneProperty().addListener((observable, previous, scene) -> {
            if (scene == null) hide.run();
        });
        javafx.event.EventHandler<KeyEvent> dismiss = event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                hide.run();
                event.consume();
            }
        };
        row.addEventHandler(KeyEvent.KEY_PRESSED, dismiss);
        tooltip.getScene().getRoot().addEventHandler(KeyEvent.KEY_PRESSED, dismiss);
    }

    /** Readies a tooltip to be a source preview popup: placed by {@link #showSourcePreview}, never moved by JavaFX. */
    static void prepareSourcePreview(Tooltip tooltip) {
        tooltip.setAutoFix(false);
        tooltip.setAnchorLocation(javafx.stage.PopupWindow.AnchorLocation.WINDOW_TOP_LEFT);
        tooltip.setMinHeight(Region.USE_PREF_SIZE);
        tooltip.setMaxHeight(Region.USE_PREF_SIZE);
    }

    /**
     * Shows {@code preview} in {@code tooltip} beside a hovered row ({@code bounds}, screen coordinates): to its right when
     * there is room, else to its left, else above or below ({@link #sourcePreviewArea}); scrolls when taller than the screen.
     * Also used by the DM chat WebView ({@code DmChatView}), whose rows are reported by the page.
     */
    static void showSourcePreview(Node owner, Bounds bounds, Region preview, Tooltip tooltip) {
        Rectangle2D area = sourcePreviewArea(bounds);
        // Reserve room for both the tooltip padding and its window's drop shadow.
        double width = area.getWidth() - 48;
        preview.setPrefWidth(width);
        preview.setMaxWidth(Double.MAX_VALUE);
        tooltip.setPrefWidth(area.getWidth() - 24);
        tooltip.setPrefHeight(100);
        tooltip.setGraphic(preview);
        tooltip.show(owner, area.getMinX(), area.getMinY());
        // Measuring before the popup has a scene and CSS underestimates wrapped text height.
        preview.applyCss();
        double height = preview.prefHeight(width);
        if (height > area.getHeight() - 48) {
            tooltip.setGraphic(null);
            ScrollPane scroll = new ScrollPane(preview);
            scroll.setFitToWidth(true);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.setPrefSize(width, area.getHeight() - 48);
            scroll.setMinHeight(Region.USE_PREF_SIZE);
            scroll.setMaxHeight(Region.USE_PREF_SIZE);
            tooltip.setGraphic(scroll);
            height = area.getHeight() - 48;
        }
        tooltip.setPrefWidth(area.getWidth() - 24);
        tooltip.setPrefHeight(height + 24);
        tooltip.getScene().getRoot().applyCss();
        tooltip.getScene().getRoot().autosize();
        tooltip.getScene().getRoot().layout();
        double y = area.getMinY();
        if (area.getMaxX() <= bounds.getMinX() || area.getMinX() >= bounds.getMaxX())
            y = Math.max(area.getMinY(), Math.min(bounds.getMinY(), area.getMaxY() - height - 48));
        else if (area.getMaxY() <= bounds.getMinY()) y = area.getMaxY() - height - 48;
        tooltip.setAnchorX(area.getMinX());
        tooltip.setAnchorY(y);
    }

    private static Rectangle2D sourcePreviewArea(Bounds bounds) {
        Rectangle2D visual = tooltipScreen(bounds);
        double gap = 8;
        double margin = 12;
        double width = Math.min(520, visual.getWidth() - 2 * margin);
        double top = visual.getMinY() + margin;
        double height = visual.getHeight() - 2 * margin;
        if (bounds.getMaxX() + gap + width <= visual.getMaxX() - margin)
            return new Rectangle2D(bounds.getMaxX() + gap, top, width, height);
        if (bounds.getMinX() - gap - width >= visual.getMinX() + margin)
            return new Rectangle2D(bounds.getMinX() - gap - width, top, width, height);
        double x = Math.max(visual.getMinX() + margin,
                Math.min(bounds.getMinX(), visual.getMaxX() - margin - width));
        double below = visual.getMaxY() - margin - bounds.getMaxY() - gap;
        double above = bounds.getMinY() - gap - top;
        return below >= above
                ? new Rectangle2D(x, bounds.getMaxY() + gap, width, Math.max(49, below))
                : new Rectangle2D(x, top, width, Math.max(49, above));
    }

    private static Rectangle2D tooltipScreen(Bounds bounds) {
        return Screen.getScreensForRectangle(bounds.getMinX(), bounds.getMinY(), 1, 1).stream()
                .findFirst().orElse(Screen.getPrimary()).getVisualBounds();
    }

    /**
     * The tooltip is positioned relative to the control's bounds (never relative to the cursor) so it can not end up
     * under the cursor, which would trigger MOUSE_EXITED and cause a show/hide flicker. It is placed below the control,
     * or above when there is no room, and clamped horizontally to the screen.
     */
    private static void placeBesideControl(Tooltip tooltip, Bounds bounds) {
        if (!tooltip.isShowing()) {
            return;
        }
        Rectangle2D visual = tooltipScreen(bounds);
        double width = tooltip.getWidth();
        double height = tooltip.getHeight();
        double x = Math.max(visual.getMinX(), Math.min(bounds.getMinX(), visual.getMaxX() - width));
        double y = bounds.getMaxY() + TOOLTIP_CURSOR_GAP;
        if (y + height > visual.getMaxY()) {
            y = bounds.getMinY() - TOOLTIP_CURSOR_GAP - height;
        }
        tooltip.setAnchorX(x);
        tooltip.setAnchorY(y);
    }

    public static Region separator() {
        Region separator = new Region();
        separator.getStyleClass().add("vsep");
        return separator;
    }

    /**
     * Builds (and caches) a mouse cursor from an icon. The hotspot is given as a fraction of the cursor image,
     * e.g. (0.5, 0.5) for the center or (0.1, 0.9) for a pen tip in the lower left corner.
     */
    public static Cursor cursor(Ikon ikon, double hotspotFractionX, double hotspotFractionY) {
        String key = ikon.getDescription() + "@" + hotspotFractionX + "," + hotspotFractionY;
        return CURSOR_CACHE.computeIfAbsent(key, ignored -> createCursor(ikon, hotspotFractionX, hotspotFractionY, false));
    }

    /**
     * Like {@link #cursor}, but for pen-like tools: the hotspot is moved onto the glyph pixel closest to the given
     * fraction, so it lands exactly on the drawn tip (e.g. the pencil point) instead of the padding/shadow around it.
     */
    public static Cursor tipCursor(Ikon ikon, double tipFractionX, double tipFractionY) {
        String key = ikon.getDescription() + "@tip" + tipFractionX + "," + tipFractionY;
        return CURSOR_CACHE.computeIfAbsent(key, ignored -> createCursor(ikon, tipFractionX, tipFractionY, true));
    }

    /**
     * Renders (and caches) an icon glyph to an image so it can be drawn onto a canvas. Returns {@code null}
     * if the glyph cannot be rendered. Must be called on the JavaFX application thread.
     */
    public static Image image(Ikon ikon, int size, Color color) {
        String key = ikon.getDescription() + "@" + size + "," + color;
        if (IMAGE_CACHE.containsKey(key)) {
            return IMAGE_CACHE.get(key);
        }
        Image image;
        try {
            FontIcon glyph = new FontIcon(ikon);
            glyph.setIconSize(size);
            glyph.setIconColor(color);
            StackPane pane = new StackPane(glyph);
            pane.setStyle("-fx-background-color: transparent;");
            new Scene(pane, Color.TRANSPARENT);
            pane.applyCss();
            pane.layout();
            SnapshotParameters parameters = new SnapshotParameters();
            parameters.setFill(Color.TRANSPARENT);
            image = pane.snapshot(parameters, null);
        } catch (RuntimeException exception) {
            image = null;
        }
        IMAGE_CACHE.put(key, image);
        return image;
    }

    private static Cursor createCursor(Ikon ikon, double hotspotFractionX, double hotspotFractionY, boolean snapToGlyph) {
        try {
            FontIcon glyph = new FontIcon(ikon);
            glyph.setIconSize(22);
            glyph.setIconColor(Color.WHITE);
            glyph.setEffect(new DropShadow(BlurType.GAUSSIAN, Color.rgb(0, 0, 0, 0.95), 4, 0.75, 0, 0));
            StackPane pane = new StackPane(glyph);
            pane.setPadding(new Insets(3));
            pane.setStyle("-fx-background-color: transparent;");
            new Scene(pane, Color.TRANSPARENT);
            pane.applyCss();
            pane.layout();

            SnapshotParameters parameters = new SnapshotParameters();
            parameters.setFill(Color.TRANSPARENT);
            WritableImage image = pane.snapshot(parameters, null);
            double hotspotX = image.getWidth() * hotspotFractionX;
            double hotspotY = image.getHeight() * hotspotFractionY;
            if (snapToGlyph) {
                int[] tip = nearestGlyphPixel(image, hotspotX, hotspotY);
                if (tip != null) {
                    hotspotX = tip[0];
                    hotspotY = tip[1];
                }
            }
            return new ImageCursor(padToCursorSize(image), hotspotX, hotspotY);
        } catch (RuntimeException exception) {
            return Cursor.CROSSHAIR;
        }
    }

    /** Nearest pixel of the (white) glyph itself, ignoring the dark drop shadow and transparent padding. */
    private static int[] nearestGlyphPixel(Image image, double targetX, double targetY) {
        PixelReader reader = image.getPixelReader();
        int w = (int) image.getWidth();
        int h = (int) image.getHeight();
        int[] best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = reader.getArgb(x, y);
                int alpha = argb >>> 24;
                int red = (argb >> 16) & 0xFF;
                if (alpha < 128 || red < 128) {
                    continue;
                }
                double dx = x + 0.5 - targetX;
                double dy = y + 0.5 - targetY;
                double d = dx * dx + dy * dy;
                if (d < bestDistance) {
                    bestDistance = d;
                    best = new int[]{x, y};
                }
            }
        }
        return best;
    }

    /**
     * Pads the image (anchored top-left, so hotspot coordinates stay valid) to the platform's cursor size.
     * Otherwise the OS rescales the image without moving the hotspot, which shifts it off the drawn tip.
     */
    private static Image padToCursorSize(WritableImage image) {
        int w = (int) image.getWidth();
        int h = (int) image.getHeight();
        Dimension2D best = ImageCursor.getBestSize(w, h);
        int bw = (int) best.getWidth();
        int bh = (int) best.getHeight();
        if (bw < w || bh < h || (bw == w && bh == h)) {
            return image;
        }
        WritableImage padded = new WritableImage(bw, bh);
        padded.getPixelWriter().setPixels(0, 0, w, h, image.getPixelReader(), 0, 0);
        return padded;
    }
}
