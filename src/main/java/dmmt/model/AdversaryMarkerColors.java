package dmmt.model;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The DM-only marker colors of adversary tokens: 14 named colors that look very different on dark and light maps, ordered so
 * the first ones differ the most. A placed adversary takes the first color no other adversary on the map has; when all are
 * taken, the first color no adversary of the same kind has; past that, the color its kind uses least.
 */
public final class AdversaryMarkerColors {
    /** One marker color: the key saved on the token, the name the DM reads, and its sRGB hex value. */
    public record MarkerColor(String key, String name, String hex) { }

    public static final List<MarkerColor> PALETTE = List.of(
            new MarkerColor("red", "Red", "#e6194b"),
            new MarkerColor("blue", "Blue", "#4f7bff"),
            new MarkerColor("yellow", "Yellow", "#ffe119"),
            new MarkerColor("green", "Green", "#3cb44b"),
            new MarkerColor("magenta", "Magenta", "#f032e6"),
            new MarkerColor("cyan", "Cyan", "#42d4f4"),
            new MarkerColor("orange", "Orange", "#f58231"),
            new MarkerColor("purple", "Purple", "#9b4dff"),
            new MarkerColor("lime", "Lime", "#bfef45"),
            new MarkerColor("pink", "Pink", "#fabed4"),
            new MarkerColor("teal", "Teal", "#2aa198"),
            new MarkerColor("brown", "Brown", "#9a6324"),
            new MarkerColor("white", "White", "#f2f2f2"),
            new MarkerColor("lavender", "Lavender", "#dcbeff"));

    private AdversaryMarkerColors() { }

    /** The palette entry of a saved key; {@code null} for none or an unknown key. */
    public static MarkerColor of(String key) {
        if (key == null) return null;
        for (MarkerColor color : PALETTE) {
            if (color.key().equals(key)) return color;
        }
        return null;
    }

    /** Whether the token is an adversary placement (its definition carries a statblock). */
    public static boolean isAdversary(DmProject project, DmProject.TokenInstance token) {
        DmProject.TokenDefinition definition = token == null ? null : project.getTokenDefinitions().get(token.getDefinitionId());
        return definition != null && definition.getAdversary() != null;
    }

    /**
     * The kind of an adversary token, which the fallback keeps unique: the statblock's source id, else its name, else the
     * token's name.
     */
    static String kindOf(DmProject project, DmProject.TokenInstance token) {
        DmProject.TokenDefinition definition = project.getTokenDefinitions().get(token.getDefinitionId());
        if (definition == null) return "";
        DaggerheartAdversary adversary = definition.getAdversary();
        if (adversary != null && adversary.getSourceId() != null && !adversary.getSourceId().isBlank()) return "id:" + adversary.getSourceId();
        if (adversary != null && adversary.getName() != null && !adversary.getName().isBlank()) return "name:" + adversary.getName();
        return "name:" + Objects.requireNonNullElse(definition.getName(), "");
    }

    /** The color a new adversary {@code token} gets among the other adversaries of {@code project} (the token itself is skipped). */
    public static String choose(DmProject project, DmProject.TokenInstance token) {
        Set<String> used = new HashSet<>();
        Map<String, Integer> kindUses = new HashMap<>();
        String kind = kindOf(project, token);
        for (DmProject.TokenInstance other : project.getTokens()) {
            if (other == token || Objects.equals(other.getId(), token.getId()) || other.getMarkerColor() == null
                    || !isAdversary(project, other)) continue;
            used.add(other.getMarkerColor());
            if (kind.equals(kindOf(project, other))) kindUses.merge(other.getMarkerColor(), 1, Integer::sum);
        }
        for (MarkerColor color : PALETTE) {
            if (!used.contains(color.key())) return color.key();
        }
        MarkerColor least = PALETTE.getFirst();
        for (MarkerColor color : PALETTE) {
            if (kindUses.getOrDefault(color.key(), 0) < kindUses.getOrDefault(least.key(), 0)) least = color;
        }
        return least.key();
    }

    /** Gives {@code token} a color when it is an adversary without one; returns whether it changed. */
    public static boolean assign(DmProject project, DmProject.TokenInstance token) {
        if (token == null || of(token.getMarkerColor()) != null || !isAdversary(project, token)) return false;
        token.setMarkerColor(choose(project, token));
        return true;
    }

    /** Gives every adversary of the map without a color one (maps saved before marker colors), in token order. */
    public static boolean assignMissing(DmProject project) {
        if (project == null || project.getTokens() == null) return false;
        boolean changed = false;
        for (DmProject.TokenInstance token : project.getTokens()) changed |= assign(project, token);
        return changed;
    }
}
