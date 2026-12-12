package dmmt.ui;

import dmmt.model.AdversaryMarkerColors;
import dmmt.model.DaggerheartAdversary;
import dmmt.model.DmProject;
import dmmt.service.TokenLibraryService;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The statblock of an adversary: of a placed token, with its HP, Stress, tokens and defeated state, or of an Encounter
 * library entry ({@link #library}), whose tracks are disabled until it is placed on a map.
 */
public final class AdversaryStatblockWindow {
    @FunctionalInterface
    public interface ChangeHandler {
        void change(String label, Consumer<DmProject.TokenInstance> mutation);
    }

    @FunctionalInterface
    public interface RollHandler {
        /**
         * Attack rolls ask for advantage and an Experience; all other rolls are made directly. A damage roll names the attack
         * or feature it belongs to ({@code damage}; null for other rolls), so chat shows it as that adversary's damage.
         */
        void roll(String label, String expression, boolean attack, List<String> experiences, DamageSource damage);
    }

    /** The attack or feature a damage roll belongs to: its name and the statblock text shown with the roll. */
    public record DamageSource(String name, String text) {
    }

    @FunctionalInterface
    public interface ReactionHandler {
        void prompt(String label, String trait);
    }

    @FunctionalInterface
    public interface FeatureHandler {
        /** Links one feature, as plain text without roll buttons, in the chat. */
        void link(String adversary, String name, String classification, String text);
    }

    @FunctionalInterface
    public interface CountdownHandler {
        /** Creates a countdown named {@code name} (the feature) starting at {@code value}. */
        void start(String name, int value);
    }

    private static final String LIBRARY_HINT = "Place this adversary on a map to track HP, Stress and tokens.";

    private final Stage stage = new Stage();
    /** Null for a library statblock, which has no placed token. */
    private final Supplier<DmProject.TokenInstance> tokenSupplier;
    private final Supplier<DmProject.TokenDefinition> definitionSupplier;
    private final ChangeHandler changes;
    private final RollHandler rolls;
    private final ReactionHandler reactions;
    private final FeatureHandler featureLinks;
    private final CountdownHandler countdowns;
    private final VBox content = new VBox(10);
    private final ScrollPane scroll = new ScrollPane(content);
    /** The token name, which leads over the imported statblock's name. */
    private String adversaryName;

    public AdversaryStatblockWindow(Window owner, Supplier<DmProject.TokenInstance> tokenSupplier,
                                    Supplier<DmProject.TokenDefinition> definitionSupplier,
                                    ChangeHandler changes, RollHandler rolls, ReactionHandler reactions,
                                    FeatureHandler featureLinks, CountdownHandler countdowns) {
        this.tokenSupplier = tokenSupplier;
        this.definitionSupplier = definitionSupplier;
        this.changes = changes;
        this.rolls = rolls;
        this.reactions = reactions;
        this.featureLinks = featureLinks;
        this.countdowns = countdowns;
        stage.initOwner(owner);
        stage.setTitle("Adversary");
        stage.setMinWidth(440);
        stage.setWidth(560);
        stage.setHeight(720);
        content.setPadding(new Insets(16));
        content.getStyleClass().add("adversary-content");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("adversary-scroll");
        Scene scene = new Scene(scroll);
        var stylesheet = AdversaryStatblockWindow.class.getResource("/dmmt/ui/dark.css");
        if (stylesheet != null) scene.getStylesheets().add(stylesheet.toExternalForm());
        stage.setScene(scene);
        refresh();
        stage.show();
    }

    /** The statblock of an Encounter library adversary: rolls and links work, the tracks wait for a placed token. */
    public static AdversaryStatblockWindow library(Window owner, Supplier<DmProject.TokenDefinition> definition,
                                                   RollHandler rolls, ReactionHandler reactions,
                                                   FeatureHandler featureLinks, CountdownHandler countdowns) {
        return new AdversaryStatblockWindow(owner, null, definition, (label, mutation) -> { }, rolls, reactions,
                featureLinks, countdowns);
    }

    public void focus() {
        stage.toFront();
        stage.requestFocus();
    }

    public boolean isShowing() {
        return stage.isShowing();
    }

    public void refresh() {
        boolean library = tokenSupplier == null;
        DmProject.TokenInstance token = library ? null : tokenSupplier.get();
        DmProject.TokenDefinition definition = definitionSupplier.get();
        if (!library && token == null || definition == null || definition.getAdversary() == null) {
            stage.close();
            return;
        }
        DaggerheartAdversary adversary = definition.getAdversary();
        adversaryName = TokenLibraryService.adversaryName(definition);
        double scrollPosition = scroll.getVvalue();
        content.getChildren().clear();
        var marker = token == null ? null : AdversaryMarkerColors.of(token.getMarkerColor());
        stage.setTitle(marker == null ? adversaryName : adversaryName + " · " + marker.name());
        DaggerheartAdversary.CombatState state = token == null ? null : token.getAdversaryState();

        Label nameHeading = StatblockParts.heading(adversaryName);
        if (marker != null) {
            // The token's DM-only marker color, so an open statblock can be matched to its token.
            var swatch = new javafx.scene.shape.Circle(7, javafx.scene.paint.Color.web(marker.hex()));
            swatch.setStroke(javafx.scene.paint.Color.web("#0b0d10"));
            swatch.setStrokeWidth(1.5);
            nameHeading.setGraphic(swatch);
            nameHeading.setGraphicTextGap(8);
            Tooltip.install(swatch, new Tooltip("Marker color: " + marker.name()));
        }
        VBox header = new VBox(4, nameHeading,
                StatblockParts.subtitle("Tier " + adversary.getTier() + optional(" · ", adversary.getCategoryDisplayText())));
        content.getChildren().add(header);
        if (has(adversary.getDescription())) {
            content.getChildren().add(StatblockParts.wrapped(adversary.getDescription(), "adversary-description"));
        }
        if (has(adversary.getMotivesAndTactics())) {
            content.getChildren().addAll(StatblockParts.caption("Motives & Tactics"),
                    StatblockParts.wrapped(adversary.getMotivesAndTactics(), "adversary-description"));
        }
        content.getChildren().add(new Separator());

        HBox stats = new HBox(8, StatblockParts.stat("Difficulty", Integer.toString(adversary.getDifficulty())),
                StatblockParts.stat("Major", threshold(adversary, 0)), StatblockParts.stat("Severe", threshold(adversary, 1)));
        content.getChildren().add(stats);

        VBox vitals = StatblockParts.card(8);
        vitals.getChildren().add(resourceRow("HP", adversary.getMaxHp(), state == null ? 0 : state.getMarkedHp(), true, library));
        vitals.getChildren().add(resourceRow("Stress", adversary.getMaxStress(),
                state == null ? 0 : state.getMarkedStress(), false, library));
        vitals.getChildren().add(new Separator());
        vitals.getChildren().add(tokensRow(state, library));
        if (library) vitals.getChildren().add(StatblockParts.wrapped(LIBRARY_HINT, "adversary-caption"));
        content.getChildren().add(vitals);

        content.getChildren().add(StatblockParts.section("Standard Attack"));
        String attackName = adversary.getDefaultAttackName() == null ? "Attack" : adversary.getDefaultAttackName();
        String attackRange = adversary.getDefaultAttackRange() == null ? "" : " · " + adversary.getDefaultAttackRange();
        FlowPane attackRolls = new FlowPane(8, 6);
        var attack = StatblockParts.rollButton("Attack " + modifier(adversary.getAttackModifier()));
        attack.setOnAction(event -> rolls.roll(attack.getText(), "1d20" + signed(adversary.getAttackModifier()), true,
                adversary.getExperiences(), null));
        attackRolls.getChildren().add(attack);
        if (has(adversary.getDefaultAttackDamage())) {
            var damage = StatblockParts.rollButton(adversary.getDefaultAttackDamage());
            DamageSource source = new DamageSource(attackName, attackName + attackRange + ": " + adversary.getDefaultAttackDamage());
            damage.setOnAction(event -> rolls.roll(damage.getText(),
                    StatblockParts.diceExpression(adversary.getDefaultAttackDamage()), false, List.of(), source));
            attackRolls.getChildren().add(damage);
        }
        content.getChildren().add(StatblockParts.card(8,
                StatblockParts.wrapped(attackName + attackRange, "adversary-feature-name"), attackRolls));

        if (adversary.getFeatures() != null && !adversary.getFeatures().isEmpty()) {
            content.getChildren().add(StatblockParts.section("Features"));
            for (DaggerheartAdversary.Feature feature : adversary.getFeatures()) {
                Node title = StatblockParts.featureTitle(feature.getName(), feature.getClassification(),
                        StatblockParts.linkButton(feature.getName(), () -> featureLinks.link(adversaryName,
                                feature.getName(), feature.getClassification(), feature.getDescription())));
                content.getChildren().add(StatblockParts.card(6, title, StatblockParts.inlineText(feature.getDescription(),
                        actions(adversary, feature), () -> stage)));
            }
        }
        if (adversary.getExperiences() != null && !adversary.getExperiences().isEmpty()) {
            content.getChildren().addAll(StatblockParts.section("Experiences"), StatblockParts.card(6,
                    StatblockParts.wrapped(String.join(", ", adversary.getExperiences()), "adversary-description")));
        }
        Platform.runLater(() -> scroll.setVvalue(scrollPosition));
    }

    private StatblockParts.InlineActions actions(DaggerheartAdversary adversary, DaggerheartAdversary.Feature feature) {
        DamageSource source = new DamageSource(feature.getName(), feature.getDescription());
        return new StatblockParts.InlineActions() {
            @Override
            public void roll(String label, String expression, boolean damage) {
                rolls.roll(label, expression, false, List.of(), damage ? source : null);
            }

            @Override
            public void reaction(String trait) {
                reactions.prompt(adversaryName + " · " + trait + " Reaction", trait);
            }

            @Override
            public void countdown(int value) {
                countdowns.start(feature.getName() == null ? adversaryName : feature.getName(), value);
            }

            @Override
            public boolean attacks() {
                return true;
            }

            @Override
            public void attack(String label) {
                rolls.roll(label, "1d20" + signed(adversary.getAttackModifier()), true, adversary.getExperiences(), null);
            }
        };
    }

    private Node resourceRow(String name, int maximum, int marked, boolean hp, boolean library) {
        Label label = new Label(name + " " + marked + "/" + maximum);
        label.getStyleClass().add("adversary-resource-label");
        label.setMinWidth(78);
        label.setPrefWidth(78);
        label.setMaxWidth(78);
        if (library) label.setTooltip(new Tooltip(LIBRARY_HINT));
        FlowPane slots = new FlowPane(4, 4);
        HBox.setHgrow(slots, Priority.ALWAYS);
        for (int i = 0; i < maximum; i++) {
            final int slot = i;
            ToggleButton mark = new ToggleButton();
            mark.setSelected(i < marked);
            mark.setDisable(library);
            mark.setAccessibleText(name + " slot " + (i + 1));
            mark.getStyleClass().addAll("adversary-resource", hp ? "hp" : "stress");
            mark.setMinSize(StatblockParts.SLOT, StatblockParts.SLOT);
            mark.setPrefSize(StatblockParts.SLOT, StatblockParts.SLOT);
            mark.setMaxSize(StatblockParts.SLOT, StatblockParts.SLOT);
            mark.setOnAction(event -> updateState(hp ? "Mark HP" : "Mark Stress", state -> {
                if (hp) state.setMarkedHp(slot < marked ? slot : slot + 1);
                else state.setMarkedStress(slot < marked ? slot : slot + 1);
            }));
            slots.getChildren().add(mark);
        }
        HBox row = new HBox(10, label, slots);
        row.setAlignment(Pos.TOP_LEFT);
        return row;
    }

    private Node tokensRow(DaggerheartAdversary.CombatState state, boolean library) {
        ToggleButton defeated = new ToggleButton("Defeated");
        defeated.getStyleClass().add("adversary-defeated");
        defeated.setSelected(state != null && state.isDead());
        defeated.setDisable(library);
        defeated.setOnAction(event -> updateState("Change defeated state",
                token -> token.setDead(defeated.isSelected())));
        return StatblockParts.tokensRow(state == null ? 0 : state.getTokens(), !library, LIBRARY_HINT, "adversary",
                () -> updateState("Remove adversary token", token -> token.setTokens(Math.max(0, token.getTokens() - 1))),
                () -> updateState("Add adversary token", token -> token.setTokens(token.getTokens() + 1)),
                defeated);
    }

    private void updateState(String label, Consumer<DaggerheartAdversary.CombatState> mutation) {
        if (tokenSupplier == null) return;
        changes.change(label, token -> {
            DaggerheartAdversary.CombatState state = token.getAdversaryState();
            if (state == null) state = new DaggerheartAdversary.CombatState(0, 0, 0, false);
            else state = new DaggerheartAdversary.CombatState(
                    state.getMarkedHp(), state.getMarkedStress(), state.getTokens(), state.isDead());
            mutation.accept(state);
            DaggerheartAdversary adversary = definitionSupplier.get().getAdversary();
            state.setMarkedHp(Math.clamp(state.getMarkedHp(), 0, adversary.getMaxHp()));
            state.setMarkedStress(Math.clamp(state.getMarkedStress(), 0, adversary.getMaxStress()));
            token.setAdversaryState(state);
        });
        refresh();
    }

    private static boolean has(String value) {
        return value != null && !value.isBlank();
    }

    private static String threshold(DaggerheartAdversary adversary, int part) {
        String value = adversary.getDamageThresholds();
        if (value == null) return "—";
        String[] parts = value.split("/", -1);
        return parts.length > part ? parts[part].trim() : value;
    }

    private static String modifier(String adversary) {
        return adversary == null || adversary.isBlank() ? "+0" : adversary;
    }

    private static String signed(String value) {
        if (value == null || value.isBlank()) return "+0";
        String trimmed = value.trim();
        return trimmed.startsWith("+") || trimmed.startsWith("-") ? trimmed : "+" + trimmed;
    }

    private static String optional(String separator, String value) {
        return value == null || value.isBlank() ? "" : separator + value;
    }
}
