package dmmt.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignT;

import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The building blocks of the Daggerheart statblocks (adversaries and environments), so both look alike: heading, subtitle,
 * captions, stat boxes, cards, the Tokens stepper, the link-in-chat button and feature text whose dice, reaction rolls and
 * countdowns are buttons.
 */
public final class StatblockParts {
    public static final double ROLL_HEIGHT = 18;
    public static final double SLOT = 22;

    static final String DICE_EXPRESSION = "(?:\\d*d\\d+)(?:\\s*[+-]\\s*(?:\\d*d\\d+|\\d+))*";
    private static final String COUNTDOWN_TEXT = "(?:(?:Progress|Consequence|Loop|Dynamic|Standard)\\s+)?Countdown\\s*\\(\\s*(\\d{1,3})\\s*\\)";
    private static final Pattern INLINE_ACTION = Pattern.compile(
            "(?i)(" + COUNTDOWN_TEXT + "|"
                    + DICE_EXPRESSION + "(?:\\s+(?:direct\\s+)?(?:physical|magic)\\s+damage)?|"
                    + "make an attack|"
                    + "(?:Strength|Agility|Finesse|Instinct|Presence|Knowledge)\\s+Reaction\\s+Roll)");
    private static final Pattern COUNTDOWN = Pattern.compile("(?i)" + COUNTDOWN_TEXT);
    static final Pattern MARKDOWN_LINK = Pattern.compile("\\[([^\\]]+)]\\(([^)\\s]+)\\)");
    private static final Pattern DAMAGE_AFTER = Pattern.compile("(?i)\\s+damage\\b");
    private static final Pattern REACTION = Pattern.compile(
            "(?i)(Strength|Agility|Finesse|Instinct|Presence|Knowledge)\\s+Reaction\\s+Roll");
    private static final Pattern DICE = Pattern.compile("(?i)" + DICE_EXPRESSION);

    /** What the buttons in a statblock's feature text do. */
    public interface InlineActions {
        /** Rolls dice; {@code damage} tells whether the text calls them damage. */
        void roll(String label, String expression, boolean damage);

        /** Prompts the players for a reaction roll with {@code trait}. */
        void reaction(String trait);

        /** Creates a countdown at {@code value}, named after the feature. */
        void countdown(int value);

        /** Whether "make an attack" is an attack roll button; environments have no attack. */
        default boolean attacks() {
            return false;
        }

        /** Makes the statblock's standard attack roll. */
        default void attack(String label) {
        }
    }

    private StatblockParts() {
    }

    public static Label heading(String title) {
        Label label = new Label(title);
        label.setWrapText(true);
        label.getStyleClass().add("adversary-heading");
        return label;
    }

    public static Label subtitle(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("adversary-subtitle");
        return label;
    }

    public static Label wrapped(String text, String styleClass) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        label.getStyleClass().add(styleClass);
        return label;
    }

    public static Label caption(String text) {
        Label caption = new Label(text.toUpperCase(Locale.ROOT));
        caption.getStyleClass().add("adversary-caption");
        return caption;
    }

    public static Label section(String title) {
        Label label = new Label(title.toUpperCase(Locale.ROOT));
        label.getStyleClass().add("adversary-section");
        return label;
    }

    public static VBox card(double spacing, Node... children) {
        VBox card = new VBox(spacing, children);
        card.getStyleClass().add("adversary-card");
        return card;
    }

    public static VBox stat(String name, String value) {
        Label number = new Label(value);
        number.getStyleClass().add("adversary-stat-value");
        VBox box = new VBox(2, caption(name), number);
        box.setAlignment(Pos.CENTER);
        box.getStyleClass().add("adversary-stat");
        HBox.setHgrow(box, Priority.ALWAYS);
        box.setMaxWidth(Double.MAX_VALUE);
        box.setPrefWidth(0);
        return box;
    }

    /**
     * The generic token stepper: "Tokens n" with − and +, and {@code trailing} (such as the Defeated toggle) on the right.
     * Disabled steppers explain why in {@code disabledReason}, shown as the label's tooltip.
     */
    public static HBox tokensRow(int count, boolean enabled, String disabledReason, String subject,
                                 Runnable remove, Runnable add, Node trailing) {
        Label value = new Label("Tokens " + count);
        value.getStyleClass().add("adversary-resource-label");
        value.setMinWidth(78);
        Button minus = new Button("−");
        Button plus = new Button("+");
        for (Button button : java.util.List.of(minus, plus)) {
            button.getStyleClass().add("adversary-step");
            button.setMinSize(SLOT, SLOT);
            button.setPrefSize(SLOT, SLOT);
            button.setDisable(!enabled);
        }
        minus.setAccessibleText("Remove " + subject + " token");
        plus.setAccessibleText("Add " + subject + " token");
        minus.setOnAction(event -> remove.run());
        plus.setOnAction(event -> add.run());
        if (!enabled && disabledReason != null) value.setTooltip(new Tooltip(disabledReason));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(8, value, minus, plus, spacer);
        if (trailing != null) row.getChildren().add(trailing);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /** The feature title row: name, classification chip and the link-in-chat button. */
    public static HBox featureTitle(String name, String classification, Button link) {
        HBox title = new HBox(8);
        title.setAlignment(Pos.CENTER_LEFT);
        Label label = wrapped(name, "adversary-feature-name");
        label.setMinWidth(0);
        title.getChildren().add(label);
        if (classification != null && !classification.isBlank()) {
            Label kind = new Label(classification);
            kind.getStyleClass().add("adversary-chip");
            title.getChildren().add(kind);
        }
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        title.getChildren().addAll(spacer, link);
        return title;
    }

    /** The speech-bubble button that links a feature, as plain text, in the chat. */
    public static Button linkButton(String featureName, Runnable link) {
        SVGPath icon = new SVGPath();
        icon.setContent("M4 4h16v12H9l-5 5ZM8 8h8M8 12h5");
        icon.setFill(null);
        icon.setStroke(Color.web("#d8dee9"));
        icon.setStrokeWidth(1.6);
        icon.setScaleX(0.7);
        icon.setScaleY(0.7);
        Button button = new Button();
        button.setGraphic(new Group(icon));
        button.getStyleClass().add("adversary-roll");
        button.setMinHeight(ROLL_HEIGHT + 4);
        button.setPrefHeight(ROLL_HEIGHT + 4);
        button.setMaxHeight(ROLL_HEIGHT + 4);
        button.setTooltip(new Tooltip("Link " + featureName + " in chat"));
        button.setAccessibleText("Link " + featureName + " in chat");
        button.setOnAction(event -> link.run());
        return button;
    }

    /**
     * Feature text with buttons: dice roll (and post damage when the text calls them damage), reaction rolls prompt the
     * players, "make an attack" rolls the attack, and countdowns create a countdown. Web links open in the browser.
     */
    public static TextFlow inlineText(String value, InlineActions actions, Supplier<Window> owner) {
        TextFlow flow = new TextFlow();
        flow.getStyleClass().add("adversary-flow");
        flow.setLineSpacing(4);
        if (value == null || value.isBlank()) return flow;
        Matcher links = MARKDOWN_LINK.matcher(value);
        int linkEnd = 0;
        while (links.find()) {
            addActions(flow, value.substring(linkEnd, links.start()), actions);
            String label = links.group(1);
            String url = links.group(2);
            if (LinkOpener.isWebLink(url)) {
                Hyperlink link = new Hyperlink(label);
                link.getStyleClass().add("adversary-link");
                link.setPadding(Insets.EMPTY);
                link.setTooltip(new Tooltip(url));
                link.setAccessibleText("Open " + label);
                link.setOnAction(event -> LinkOpener.open(owner.get(), url));
                flow.getChildren().add(link);
            } else {
                flow.getChildren().add(text(label));
            }
            linkEnd = links.end();
        }
        addActions(flow, value.substring(linkEnd), actions);
        return flow;
    }

    private static void addActions(TextFlow flow, String value, InlineActions actions) {
        if (value.isEmpty()) return;
        Matcher matcher = INLINE_ACTION.matcher(value);
        int last = 0;
        while (matcher.find()) {
            String action = matcher.group();
            Matcher countdown = COUNTDOWN.matcher(action);
            boolean attack = "make an attack".equalsIgnoreCase(action);
            if (attack && !actions.attacks()) continue;
            if (matcher.start() > last) flow.getChildren().add(text(value.substring(last, matcher.start())));
            Matcher reaction = REACTION.matcher(action);
            if (countdown.matches()) {
                int start = Integer.parseInt(countdown.group(1));
                Button button = rollButton(action);
                button.getStyleClass().add("countdown");
                FontIcon icon = new FontIcon(MaterialDesignT.TIMER_OUTLINE);
                icon.getStyleClass().add("adversary-countdown-icon");
                button.setGraphic(icon);
                button.setAccessibleText("Start a countdown at " + start);
                button.setTooltip(new Tooltip("Start a countdown at " + start));
                button.setDisable(start < 1);
                button.setOnAction(event -> actions.countdown(start));
                flow.getChildren().add(button);
            } else if (reaction.matches()) {
                String trait = reaction.group(1);
                Button button = rollButton(action);
                button.getStyleClass().add("reaction");
                button.setAccessibleText("Prompt players to roll a " + trait + " reaction");
                button.setOnAction(event -> actions.reaction(trait));
                flow.getChildren().add(button);
            } else if (attack) {
                Button button = rollButton(action);
                button.setOnAction(event -> actions.attack(action));
                flow.getChildren().add(button);
            } else {
                // Only dice the text calls damage ("2d6+3 magic damage", "1d8 damage") post a damage card.
                boolean dealsDamage = action.toLowerCase(Locale.ROOT).contains("damage")
                        || DAMAGE_AFTER.matcher(value).region(matcher.end(), value.length()).lookingAt();
                Button button = rollButton(action);
                String expression = diceExpression(action);
                button.setOnAction(event -> actions.roll(action, expression, dealsDamage));
                flow.getChildren().add(button);
            }
            last = matcher.end();
        }
        if (last < value.length()) flow.getChildren().add(text(value.substring(last)));
    }

    public static Text text(String value) {
        Text text = new Text(value);
        text.getStyleClass().add("adversary-text");
        return text;
    }

    /** A compact amber roll button; the {@code reaction} and {@code countdown} style classes recolor it. */
    public static Button rollButton(String text) {
        Button button = new Button(text);
        button.getStyleClass().add("adversary-roll");
        button.setMinHeight(ROLL_HEIGHT);
        button.setPrefHeight(ROLL_HEIGHT);
        button.setMaxHeight(ROLL_HEIGHT);
        button.setAccessibleText("Roll " + text);
        return button;
    }

    public static String diceExpression(String text) {
        Matcher match = DICE.matcher(text);
        return match.find() ? match.group().replaceAll("\\s+", "")
                .replaceAll("(?i)(?<!\\d)d(\\d+)", "1d$1") : text;
    }
}
