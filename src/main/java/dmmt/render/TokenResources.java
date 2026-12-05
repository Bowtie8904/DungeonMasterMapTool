package dmmt.render;

/**
 * The HUD values drawn on a token: marked and maximum HP and Stress, plus Armor (an adversary's Difficulty) and Hope
 * when known.
 */
public interface TokenResources {
    int hp();

    int maxHp();

    int stress();

    int maxStress();

    Integer armor();

    Integer hope();

    /** Values the renderer derives itself, such as an adversary's marked slots and Difficulty. */
    record Values(int hp, int maxHp, int stress, int maxStress, Integer armor, Integer hope) implements TokenResources {
    }
}
