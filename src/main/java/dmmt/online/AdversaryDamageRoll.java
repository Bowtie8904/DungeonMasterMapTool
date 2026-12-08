package dmmt.online;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What a DM damage roll from an adversary statblock adds to its roll message: the adversary and the attack or feature
 * that dealt it (the card title, "Adversary · attack"), the damage type ({@code physical}, {@code magic} or {@code null} when
 * the statblock text names none) and the statblock text the card shows on hover. Players get a "Take damage" button on it.
 */
public record AdversaryDamageRoll(String adversary, String attack, String damageType, String sourceText) {
    private static final Pattern MAGIC = Pattern.compile("\\bmag(?:ic|ical)?\\b");
    private static final Pattern PHYSICAL = Pattern.compile("\\bphy(?:s|sical)?\\b");

    /** The damage type a statblock damage text names ("phy", "physical", "mag", "magic"), or {@code null}. */
    public static String damageTypeOf(String text) {
        if (text == null) return null;
        String lower = text.toLowerCase(Locale.ROOT);
        if (MAGIC.matcher(lower).find()) return "magic";
        if (PHYSICAL.matcher(lower).find()) return "physical";
        return null;
    }
}
