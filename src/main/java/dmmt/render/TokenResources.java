package dmmt.render;

/**
 * The HUD values drawn on a token: marked and maximum HP and Stress, plus Armor (an adversary's Difficulty) and Hope
 * when known, and an adversary's Major and Severe damage thresholds.
 */
public interface TokenResources {
    int hp();

    int maxHp();

    int stress();

    int maxStress();

    Integer armor();

    Integer hope();

    /** An adversary's Major damage threshold; null for player characters and adversaries without thresholds (Minions). */
    default Integer majorThreshold() {
        return null;
    }

    /** An adversary's Severe damage threshold; null whenever {@link #majorThreshold()} is. */
    default Integer severeThreshold() {
        return null;
    }

    /** Whether {@link #armor()} is an adversary's Difficulty, drawn as a target instead of the Armor shield. */
    default boolean adversary() {
        return false;
    }

    /** An adversary's HUD values the renderer derives itself: marked slots, Difficulty and thresholds. */
    record AdversaryValues(int hp, int maxHp, int stress, int maxStress, Integer armor, Integer hope,
                           Integer majorThreshold, Integer severeThreshold) implements TokenResources {
        @Override
        public boolean adversary() {
            return true;
        }
    }
}
