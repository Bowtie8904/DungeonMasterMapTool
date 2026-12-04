package dmmt.model;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The bundled token condition icons ({@code /condition-icons/<id>_round.png}): the fixed icons of the built-in
 * conditions and the ones a custom condition can choose.
 */
public final class TokenConditionIcons {
    public static final String DEFAULT_CUSTOM_ICON_ID = "cond_bleeding";
    private static final List<String> ICON_IDS = List.of(
            "cond_bleeding", "cond_blessed", "cond_blinded", "cond_burning", "cond_charmed",
            "cond_concentrating", "cond_dead", "cond_deafened", "cond_exhaustion", "cond_frightened",
            "cond_grappled", "cond_hasted", "cond_hidden", "cond_incapacitated", "cond_invisible",
            "cond_paralyzed", "cond_petrified", "cond_poisoned", "cond_prone", "cond_raging",
            "cond_restrained", "cond_slowed", "cond_stunned", "cond_unconscious");
    private static final Set<String> BUILT_IN_ICON_IDS =
            Set.of("cond_invisible", "cond_restrained", "cond_concentrating");
    private static final Set<String> CUSTOM_ICON_IDS = ICON_IDS.stream()
            .filter(iconId -> !BUILT_IN_ICON_IDS.contains(iconId))
            .collect(Collectors.toUnmodifiableSet());

    private TokenConditionIcons() {
    }

    public static List<String> customIconIds() {
        return ICON_IDS.stream().filter(CUSTOM_ICON_IDS::contains).toList();
    }

    public static String iconId(String type, String requestedIconId) {
        return switch (type == null ? "" : type) {
            case "hidden" -> "cond_invisible";
            case "restrained" -> "cond_restrained";
            case "vulnerable" -> "cond_concentrating";
            case "custom" -> requestedIconId != null && CUSTOM_ICON_IDS.contains(requestedIconId)
                    ? requestedIconId : DEFAULT_CUSTOM_ICON_ID;
            default -> DEFAULT_CUSTOM_ICON_ID;
        };
    }

    /** Whether {@code iconId} is one a custom condition may use. */
    public static boolean isCustom(String iconId) {
        return CUSTOM_ICON_IDS.contains(iconId);
    }
}
