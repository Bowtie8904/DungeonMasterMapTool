package dmmt.ui;

import dmmt.model.DaggerheartAdversary;
import dmmt.model.DaggerheartEnvironment;
import dmmt.testkit.Fx;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Labeled;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class EnvironmentStatblockTest {
    @BeforeAll
    static void startFx() throws Exception {
        Fx.start();
    }

    /** Records what the statblock's buttons asked for. */
    private static final class Recorder implements EnvironmentStatblock.Actions {
        final List<String> calls = new ArrayList<>();
        boolean tracks;
        int tokens;

        @Override public void roll(String label, String expression, AdversaryStatblockWindow.DamageSource damage) {
            calls.add("roll " + expression + (damage == null ? "" : " damage of " + damage.name()));
        }
        @Override public void reaction(String trait) { calls.add("reaction " + trait); }
        @Override public void linkFeature(String name, String classification, String text) { calls.add("link " + name); }
        @Override public void countdown(String name, int value) { calls.add("countdown " + name + " " + value); }
        @Override public boolean tracksTokens() { return tracks; }
        @Override public int tokens() { return tokens; }
        @Override public void changeTokens(int delta) { calls.add("tokens " + delta); }
        @Override public boolean knowsAdversary(String name) { return "Test Bat".equals(name); }
        @Override public void openAdversary(String name) { calls.add("open " + name); }
    }

    private static DaggerheartEnvironment environment() {
        return DaggerheartEnvironment.builder().name("Test Grotto").tier(2).category("Exploration").difficulty(13)
                .description("Test description.").impulses("Test impulses")
                .potentialAdversaries("Bats ([Test Bat](http://localhost/?a=1), [Test Owl](http://localhost/?a=2)), rivals")
                .features(List.of(DaggerheartAdversary.Feature.builder().name("Test Bell").classification("Reaction")
                                .description("Countdown (6). When it triggers, make an attack.").build(),
                        DaggerheartAdversary.Feature.builder().name("Test Fall").classification("Action")
                                .description("Targets make an Agility Reaction Roll or take 3d10+3 physical damage "
                                        + "and need a Progress Countdown (2).").build()))
                .build();
    }

    private static Stream<Node> all(Node node) {
        return node instanceof Parent parent
                ? Stream.concat(Stream.of(node), parent.getChildrenUnmodifiable().stream().flatMap(EnvironmentStatblockTest::all))
                : Stream.of(node);
    }

    private static List<String> texts(Node root) {
        return all(root).flatMap(node -> node instanceof Labeled labeled ? Stream.of(labeled.getText())
                : node instanceof Text text ? Stream.of(text.getText()) : Stream.empty()).toList();
    }

    private static Button button(Node root, String text) {
        return all(root).filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow(() -> new AssertionError(text));
    }

    @Test
    void compactStatblockKeepsOnlyPlayDataAndItsButtonsAct() throws Exception {
        Fx.run(() -> {
            var actions = new Recorder();
            actions.tracks = true;
            actions.tokens = 3;
            VBox content = new VBox();
            EnvironmentStatblock.compact(content, environment(), "Test Grotto", actions, () -> null);
            List<String> texts = texts(content);
            assertTrue(texts.contains("Test Grotto"));
            assertTrue(texts.contains("Tier 2 · Exploration"));
            assertTrue(texts.contains("13"));
            assertTrue(texts.contains("Tokens 3"));
            assertFalse(texts.stream().anyMatch(text -> text.contains("Test description")), "No description");
            assertFalse(texts.stream().anyMatch(text -> text.contains("Test impulses")), "No impulses");
            assertTrue(all(content).noneMatch(Hyperlink.class::isInstance), "No potential adversaries");

            button(content, "Countdown (6)").fire();
            button(content, "Progress Countdown (2)").fire();
            button(content, "Agility Reaction Roll").fire();
            button(content, "3d10+3 physical damage").fire();
            button(content, "+").fire();
            assertEquals(List.of("countdown Test Bell 6", "countdown Test Fall 2", "reaction Agility",
                    "roll 3d10+3 damage of Test Fall", "tokens 1"), actions.calls);
            assertTrue(all(content).filter(Button.class::isInstance).map(Button.class::cast)
                    .noneMatch(b -> "make an attack".equals(b.getText())), "Environments have no attack to roll");
            assertTrue(button(content, "Countdown (6)").getStyleClass().contains("countdown"));
        });
    }

    @Test
    void fullStatblockShowsEverythingAndLinksOnlyKnownAdversaries() throws Exception {
        Fx.run(() -> {
            var actions = new Recorder();
            VBox content = new VBox();
            EnvironmentStatblock.full(content, environment(), "Test Grotto", null, actions, () -> null);
            List<String> texts = texts(content);
            assertTrue(texts.contains("Test description."));
            assertTrue(texts.contains("Test impulses"));
            assertTrue(texts.contains("IMPULSES"));
            assertTrue(texts.contains("POTENTIAL ADVERSARIES"));
            List<Hyperlink> links = all(content).filter(Hyperlink.class::isInstance).map(Hyperlink.class::cast).toList();
            assertEquals(List.of("Test Bat"), links.stream().map(Hyperlink::getText).toList());
            assertTrue(texts.contains("Test Owl"), "Unknown adversaries stay plain text");
            assertFalse(texts.stream().anyMatch(text -> text.contains("http")), "Export links are reduced to names");
            links.getFirst().fire();
            assertEquals(List.of("open Test Bat"), actions.calls);

            Button plus = button(content, "+");
            assertTrue(plus.isDisabled(), "Tokens wait until the environment is the shown map's environment");
            assertTrue(texts.contains("Tokens 0"));
        });
    }

    @Test
    void clickingThePillTogglesTheStatblockAndWithoutEnvironmentNeverOpensOne() throws Exception {
        Fx.run(() -> {
            var definition = dmmt.model.DmProject.TokenDefinition.builder().id("env").name("Test Grotto")
                    .environment(environment()).build();
            var overlay = new EnvironmentOverlay(new EnvironmentOverlay.Host() {
                @Override public List<dmmt.model.DmProject.TokenDefinition> environments() { return List.of(definition); }
                @Override public void choose(String id) { }
                @Override public void openFull(dmmt.model.DmProject.TokenDefinition environment) { }
                @Override public EnvironmentStatblock.Actions actions(dmmt.model.DmProject.TokenDefinition environment) {
                    return new Recorder();
                }
            });
            new javafx.scene.Scene(overlay);
            var face = (javafx.scene.control.ToggleButton)overlay.controls().get("encounter.mapEnvironment.statblock");
            assertSame(overlay.pill(), face.getParent(), "The pill's face is the toggle");
            overlay.show(definition, true);
            face.fire();
            assertTrue(overlay.statblockOpen());
            overlay.applyCss();
            assertTrue(texts(overlay).contains("Tier 2 · Exploration"), "The statblock below the pill is built");
            face.fire();
            assertFalse(overlay.statblockOpen());
            overlay.show(null, true);
            face.fire();
            assertFalse(face.isSelected(), "Without an environment the face picks one instead of opening a statblock");
            assertFalse(overlay.statblockOpen());
            overlay.applyCss();
            assertTrue(texts(overlay).contains("No environment"));
        });
    }

    @Test
    void wideArtworkNeverMakesTheStatblockWiderThanItsWindow() throws Exception {
        Fx.run(() -> {
            VBox content = new VBox(10);
            EnvironmentStatblock.full(content, environment(), "Test Grotto",
                    new javafx.scene.image.WritableImage(2400, 1200), new Recorder(), () -> null);
            assertTrue(content.prefWidth(-1) < 600, "The artwork is a cropped background, not a sized image");
            var scene = new javafx.scene.Scene(content, 400, 900);
            content.applyCss();
            content.layout();
            var banner = (javafx.scene.layout.Region)content.getChildren().getFirst();
            assertEquals(400, banner.getWidth(), .5);
            assertEquals(200, banner.getHeight(), .5, "At most 200 px high");
        });
    }

    @Test
    void inlineTextTurnsCountdownsIntoButtonsAndAttacksOnlyForAdversaries() throws Exception {
        Fx.run(() -> {
            List<String> calls = new ArrayList<>();
            var actions = new StatblockParts.InlineActions() {
                boolean attacks;
                @Override public void roll(String label, String expression, boolean damage) {
                    calls.add("roll " + expression + " " + damage);
                }
                @Override public void reaction(String trait) { calls.add("reaction " + trait); }
                @Override public void countdown(int value) { calls.add("countdown " + value); }
                @Override public boolean attacks() { return attacks; }
                @Override public void attack(String label) { calls.add("attack"); }
            };
            String text = "Start a Countdown (4), then make an attack for 2d6 damage.";
            TextFlow plain = StatblockParts.inlineText(text, actions, () -> null);
            assertEquals(text, plain.getChildren().stream().map(node -> node instanceof Button b ? b.getText()
                    : ((Text)node).getText()).reduce("", String::concat), "No text is lost around the buttons");
            assertEquals(List.of("Countdown (4)", "2d6"),
                    plain.getChildren().stream().filter(Button.class::isInstance).map(n -> ((Button)n).getText()).toList());
            actions.attacks = true;
            TextFlow adversary = StatblockParts.inlineText(text, actions, () -> null);
            adversary.getChildren().stream().filter(Button.class::isInstance).map(Button.class::cast).forEach(Button::fire);
            assertEquals(List.of("countdown 4", "attack", "roll 2d6 true"), calls);
        });
    }
}
