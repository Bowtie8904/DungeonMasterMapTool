package dmmt.ui;

import dmmt.model.DaggerheartAdversary;
import dmmt.model.DaggerheartEnvironment;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundImage;
import javafx.scene.layout.BackgroundPosition;
import javafx.scene.layout.BackgroundRepeat;
import javafx.scene.layout.BackgroundSize;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.TextFlow;
import javafx.stage.Window;

import java.util.function.Supplier;
import java.util.regex.Matcher;

/**
 * The statblock of a Daggerheart environment, built from the same parts as the adversary statblock. The full statblock
 * (Encounter library window) shows everything including the artwork; the compact one (map panel of the active
 * environment) shows only what is used in play: name, Difficulty, tokens and features.
 */
public final class EnvironmentStatblock {
    /** Why the token stepper of an environment that is not the shown map's environment is disabled. */
    public static final String TOKENS_HINT = "Make this environment the shown map's environment to track its tokens.";

    /** What the statblock's buttons and links do. */
    public interface Actions {
        /** Rolls into the chat; {@code damage} is the feature the dice are damage of, or null. */
        void roll(String label, String expression, AdversaryStatblockWindow.DamageSource damage);

        /** Asks the players for a reaction roll against the environment's Difficulty. */
        void reaction(String trait);

        /** Links one feature, as plain text, in the chat. */
        void linkFeature(String name, String classification, String text);

        /** Creates a countdown named {@code name} starting at {@code value}. */
        void countdown(String name, int value);

        /** Whether this environment is the shown map's environment, so its tokens can be tracked. */
        boolean tracksTokens();

        /** The tokens on the environment of the shown map. */
        int tokens();

        /** Adds {@code delta} (±1) tokens to the environment of the shown map. */
        void changeTokens(int delta);

        /** Whether the Adversaries library has an adversary called {@code name}. */
        default boolean knowsAdversary(String name) {
            return false;
        }

        /** Opens the statblock of the library adversary called {@code name}. */
        default void openAdversary(String name) {
        }
    }

    private EnvironmentStatblock() {
    }

    /** The full statblock; {@code artwork} (may be null) is shown on top, to the DM only. */
    public static void full(VBox content, DaggerheartEnvironment environment, String name, Image artwork,
                            Actions actions, Supplier<Window> owner) {
        if (artwork != null) content.getChildren().add(banner(artwork));
        content.getChildren().add(header(environment, name));
        if (has(environment.getDescription()))
            content.getChildren().add(StatblockParts.wrapped(environment.getDescription(), "adversary-description"));
        if (has(environment.getImpulses())) {
            content.getChildren().addAll(StatblockParts.caption("Impulses"),
                    StatblockParts.wrapped(environment.getImpulses(), "adversary-description"));
        }
        if (has(environment.getPotentialAdversaries())) {
            content.getChildren().addAll(StatblockParts.caption("Potential adversaries"),
                    potentialAdversaries(environment.getPotentialAdversaries(), actions));
        }
        content.getChildren().add(new Separator());
        content.getChildren().add(new HBox(8, StatblockParts.stat("Difficulty", Integer.toString(environment.getDifficulty()))));
        content.getChildren().add(StatblockParts.card(8, tokensRow(actions)));
        features(content, environment, name, actions, owner);
    }

    /** The compact statblock of the active environment: no description, impulses, adversaries or artwork. */
    public static void compact(VBox content, DaggerheartEnvironment environment, String name, Actions actions,
                               Supplier<Window> owner) {
        content.getChildren().add(header(environment, name));
        // Difficulty in its own stat box, the tokens in their own card beside it, so the two never read as one.
        VBox difficulty = StatblockParts.stat("Difficulty", Integer.toString(environment.getDifficulty()));
        difficulty.setMinWidth(96);
        difficulty.setPrefWidth(96);
        difficulty.setMaxWidth(96);
        HBox.setHgrow(difficulty, Priority.NEVER);
        VBox tokens = StatblockParts.card(0, tokensRow(actions));
        tokens.setAlignment(Pos.CENTER_LEFT);
        tokens.setMaxHeight(Double.MAX_VALUE);
        HBox.setHgrow(tokens, Priority.ALWAYS);
        HBox row = new HBox(8, difficulty, tokens);
        row.setFillHeight(true);
        content.getChildren().add(row);
        features(content, environment, name, actions, owner);
    }

    private static Node header(DaggerheartEnvironment environment, String name) {
        String category = has(environment.getCategory()) ? " · " + environment.getCategory() : "";
        return new VBox(4, StatblockParts.heading(name), StatblockParts.subtitle("Tier " + environment.getTier() + category));
    }

    private static HBox tokensRow(Actions actions) {
        boolean tracked = actions.tracksTokens();
        return StatblockParts.tokensRow(tracked ? actions.tokens() : 0, tracked, TOKENS_HINT, "environment",
                () -> actions.changeTokens(-1), () -> actions.changeTokens(1), null);
    }

    private static void features(VBox content, DaggerheartEnvironment environment, String name, Actions actions,
                                 Supplier<Window> owner) {
        if (environment.getFeatures() == null || environment.getFeatures().isEmpty()) return;
        content.getChildren().add(StatblockParts.section("Features"));
        for (DaggerheartAdversary.Feature feature : environment.getFeatures()) {
            String featureName = has(feature.getName()) ? feature.getName() : name;
            Node title = StatblockParts.featureTitle(featureName, feature.getClassification(),
                    StatblockParts.linkButton(featureName, () -> actions.linkFeature(featureName,
                            feature.getClassification(), feature.getDescription())));
            var damage = new AdversaryStatblockWindow.DamageSource(featureName, feature.getDescription());
            content.getChildren().add(StatblockParts.card(6, title, StatblockParts.inlineText(feature.getDescription(),
                    new StatblockParts.InlineActions() {
                        @Override
                        public void roll(String label, String expression, boolean dealsDamage) {
                            actions.roll(label, expression, dealsDamage ? damage : null);
                        }

                        @Override
                        public void reaction(String trait) {
                            actions.reaction(trait);
                        }

                        @Override
                        public void countdown(int value) {
                            actions.countdown(featureName, value);
                        }
                    }, owner)));
        }
    }

    /** The export's adversary names: links to library adversaries of that name, plain text otherwise. */
    static TextFlow potentialAdversaries(String value, Actions actions) {
        TextFlow flow = new TextFlow();
        flow.getStyleClass().add("adversary-flow");
        flow.setLineSpacing(4);
        Matcher links = StatblockParts.MARKDOWN_LINK.matcher(value);
        int last = 0;
        while (links.find()) {
            if (links.start() > last) flow.getChildren().add(StatblockParts.text(value.substring(last, links.start())));
            String label = links.group(1).trim();
            if (actions.knowsAdversary(label)) {
                Hyperlink link = new Hyperlink(label);
                link.getStyleClass().add("adversary-link");
                link.setPadding(Insets.EMPTY);
                link.setAccessibleText("Open the statblock of " + label);
                link.setOnAction(event -> actions.openAdversary(label));
                flow.getChildren().add(link);
            } else {
                flow.getChildren().add(StatblockParts.text(label));
            }
            last = links.end();
        }
        if (last < value.length()) flow.getChildren().add(StatblockParts.text(value.substring(last)));
        return flow;
    }

    /**
     * The artwork as a cover background: as wide as the statblock, at most 200 px high, cropped around its centre. Being
     * a background, it never makes the statblock wider than its window.
     */
    private static Node banner(Image artwork) {
        Region frame = new Region();
        frame.getStyleClass().add("environment-banner");
        frame.setBackground(new Background(new BackgroundImage(artwork, BackgroundRepeat.NO_REPEAT,
                BackgroundRepeat.NO_REPEAT, BackgroundPosition.CENTER,
                new BackgroundSize(BackgroundSize.AUTO, BackgroundSize.AUTO, false, false, false, true))));
        frame.setMinWidth(0);
        frame.setPrefWidth(0);
        frame.setMaxWidth(Double.MAX_VALUE);
        double ratio = artwork.getWidth() > 0 ? artwork.getHeight() / artwork.getWidth() : .5;
        Rectangle clip = new Rectangle();
        clip.setArcWidth(14);
        clip.setArcHeight(14);
        clip.widthProperty().bind(frame.widthProperty());
        clip.heightProperty().bind(frame.heightProperty());
        frame.setClip(clip);
        frame.setPrefHeight(200);
        frame.widthProperty().addListener((obs, was, width) -> {
            double height = Math.min(200, width.doubleValue() * ratio);
            frame.setMinHeight(height);
            frame.setPrefHeight(height);
            frame.setMaxHeight(height);
        });
        return frame;
    }

    private static boolean has(String value) {
        return value != null && !value.isBlank();
    }
}
