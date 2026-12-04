package dmmt.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** The normal form of map tags: trimmed, uppercase, non-blank and free of case-insensitive duplicates. */
public final class MapTags {
    private MapTags() {
    }

    /** Trimmed, uppercase, non-blank tags without case-insensitive duplicates, in their original order. */
    public static List<String> normalize(Collection<String> tags) {
        List<String> result = new ArrayList<>();
        if (tags == null) {
            return result;
        }
        Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String tag : tags) {
            if (tag == null) {
                continue;
            }
            String trimmed = tag.trim();
            if (!trimmed.isEmpty() && seen.add(trimmed)) {
                String uppercase = trimmed.toUpperCase(Locale.ROOT);
                if (!containsTag(result, uppercase)) {
                    result.add(uppercase);
                }
            }
        }
        return result;
    }

    /** Whether {@code tags} contains {@code tag}, ignoring case and surrounding spaces. */
    public static boolean containsTag(Collection<String> tags, String tag) {
        if (tags == null || tag == null) {
            return false;
        }
        String wanted = tag.trim();
        for (String existing : tags) {
            if (existing != null && existing.trim().equalsIgnoreCase(wanted)) {
                return true;
            }
        }
        return false;
    }
}
