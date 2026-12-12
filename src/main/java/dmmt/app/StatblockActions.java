package dmmt.app;

import dmmt.online.AdversaryDamageRoll;
import dmmt.online.OnlineSessionController;
import dmmt.ui.AdversaryRollWindow;
import javafx.stage.Window;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * What the buttons of the adversary and environment statblocks do in the hosted Online Play session: roll into the chat,
 * prompt the players for reaction rolls, link features in the chat and create countdowns. Every action reports why it
 * did nothing when no session runs. Runs on the JavaFX application thread.
 */
final class StatblockActions {
    /** Longest countdown name a campaign accepts. */
    private static final int MAX_COUNTDOWN_NAME = 100;

    private final Supplier<OnlineSessionController> online;
    private final Supplier<Window> owner;
    private final BooleanSupplier secretRolls;
    private final Consumer<String> status;

    StatblockActions(Supplier<OnlineSessionController> online, Supplier<Window> owner, BooleanSupplier secretRolls,
                     Consumer<String> status) {
        this.online = online;
        this.owner = owner;
        this.secretRolls = secretRolls;
        this.status = status;
    }

    private OnlineSessionController running(String missing) {
        OnlineSessionController controller = online.get();
        if (controller == null || !controller.running()) {
            status.accept(missing);
            return null;
        }
        return controller;
    }

    /** Rolls into the chat; attack rolls first ask for advantage and an Experience. {@code damage} posts a damage card. */
    void roll(String label, String expression, boolean attack, List<String> experiences, AdversaryDamageRoll damage) {
        OnlineSessionController controller = running("Start an online session to roll into the chat.");
        if (controller == null) return;
        Optional<String> roll = attack
                ? AdversaryRollWindow.show(owner.get(), label, expression, experiences)
                : Optional.of(expression);
        roll.ifPresent(value -> {
            // Public roll, secret when the chat's secret-roll toggle (ui.chat.secretRoll) is on.
            String error = value == null || value.isBlank() ? "Enter dice to roll."
                    : controller.rollDice(value, null, secretRolls.getAsBoolean(), damage);
            if (error != null) status.accept(error);
        });
    }

    /** Asks the players for a reaction roll; {@code difficulty} is hidden from them (null or below 1 for none). */
    void reaction(String trait, Integer difficulty) {
        OnlineSessionController controller = running("Start an online session to send player reaction prompts.");
        if (controller == null) return;
        String error = controller.sendReactionPrompt(trait, difficulty == null || difficulty < 1 ? null : difficulty);
        if (error != null) status.accept(error);
    }

    /** Links one feature of {@code source} (an adversary or environment) as plain text in the chat. */
    void linkFeature(String source, String name, String classification, String text) {
        OnlineSessionController controller = running("Start an online session to link features in the chat.");
        if (controller == null) return;
        String error = controller.shareAdversaryFeature(source, name, classification, text);
        status.accept(error != null ? error : name + " linked in chat.");
    }

    /** Creates a countdown named after the feature, starting at {@code value}. */
    void countdown(String name, int value) {
        OnlineSessionController controller = running("Start an online session to create countdowns.");
        if (controller == null) return;
        String trimmed = name == null || name.isBlank() ? "Countdown" : name.trim();
        if (trimmed.length() > MAX_COUNTDOWN_NAME) trimmed = trimmed.substring(0, MAX_COUNTDOWN_NAME).trim();
        try {
            controller.addCountdown(trimmed, value);
            status.accept("Countdown " + trimmed + " started at " + value + ".");
        } catch (IOException | IllegalArgumentException | IllegalStateException ex) {
            status.accept("Online Play: could not create the countdown: " + ex.getMessage());
        }
    }
}
