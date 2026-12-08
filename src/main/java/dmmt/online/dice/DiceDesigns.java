package dmmt.online.dice;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A player's dice on the physical dice tray: their Hope die, Fear die and every other die ({@code DiceDesigns} in
 * {@code web/src/dice3d/types.ts}). Stored per player in the campaign; {@link #DEFAULT} when a player chose none.
 */
public record DiceDesigns(DieDesign hope, DieDesign fear, DieDesign other) {
    public static final DiceDesigns DEFAULT = new DiceDesigns(new DieDesign("#d9a93a", "#3a2606", "gloss"),
            new DieDesign("#4b3279", "#eadcff", "gloss"), new DieDesign("#2b3747", "#e2edfa", "matte"));
    /** The DM's dice (the DM chooses no design). */
    public static final DieDesign DM = new DieDesign("#e8e0cc", "#3a2a1a", "matte");
    public static final DiceDesigns DM_DESIGNS = new DiceDesigns(DM, DM, DM);

    public DiceDesigns {
        if (hope == null || fear == null || other == null)
            throw new IllegalArgumentException("Dice designs need hope, fear and other.");
    }

    /** Designs from their JSON form ({@code {hope, fear, other}}); invalid ones are refused with {@link IllegalArgumentException}. */
    public static DiceDesigns parse(JsonNode node) {
        if (node == null || !node.isObject()) throw new IllegalArgumentException("Dice designs need hope, fear and other.");
        return new DiceDesigns(DieDesign.parse(node.get("hope")), DieDesign.parse(node.get("fear")), DieDesign.parse(node.get("other")));
    }

    /** The stored designs, or {@link #DEFAULT} when there are none. */
    public static DiceDesigns orDefault(DiceDesigns stored) {
        return stored == null ? DEFAULT : stored;
    }

    /** The design of a die by its role ({@code hope}, {@code fear}, anything else: {@code other}). */
    public DieDesign forRole(String role) {
        return switch (role) {
            case "hope" -> hope;
            case "fear" -> fear;
            default -> other;
        };
    }
}
