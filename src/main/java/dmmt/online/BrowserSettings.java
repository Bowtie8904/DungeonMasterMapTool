package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * A player's browser settings as the host keeps them: the "dmmt." keys a player's page writes to local storage, copied onto
 * the player account so a new session URL (a new origin, so empty storage) starts with the player's own settings.
 * The host only stores the strings; the page decides what they mean.
 */
final class BrowserSettings {
    static final int MAX_ENTRIES = 500;
    static final int MAX_KEY_LENGTH = 300;
    static final int MAX_VALUE_LENGTH = 20_000;
    static final int MAX_TOTAL_CHARS = 256_000;
    private static final Pattern KEY = Pattern.compile("dmmt\\.[\\x21-\\x7e]{1," +(MAX_KEY_LENGTH - 5) + "}");

    private BrowserSettings() {
    }

    /**
     * {@code current} with the changes of {@code changes} (an object of key to string, or to null to forget the key).
     *
     * @throws IllegalArgumentException when a change is malformed or the result is over the limits
     */
    static Map<String, String> merge(Map<String, String> current, JsonNode changes) {
        if (changes == null || !changes.isObject()) throw new IllegalArgumentException("Browser settings must be an object.");
        Map<String, String> next = new TreeMap<>(current == null ? Map.of() : current);
        for (Iterator<Map.Entry<String, JsonNode>> it = changes.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> change = it.next();
            if (!KEY.matcher(change.getKey()).matches())
                throw new IllegalArgumentException("Browser setting names must start with dmmt. and be at most " + MAX_KEY_LENGTH + " characters.");
            JsonNode value = change.getValue();
            if (value.isNull()) next.remove(change.getKey());
            else if (value.isTextual() && value.asText().length() <= MAX_VALUE_LENGTH) next.put(change.getKey(), value.asText());
            else throw new IllegalArgumentException("Browser setting values must be text of at most " + MAX_VALUE_LENGTH + " characters.");
        }
        if (next.size() > MAX_ENTRIES) throw new IllegalArgumentException("Too many browser settings (at most " + MAX_ENTRIES + ").");
        long total = next.entrySet().stream().mapToLong(e -> e.getKey().length() + e.getValue().length()).sum();
        if (total > MAX_TOTAL_CHARS) throw new IllegalArgumentException("The browser settings are too large.");
        return next;
    }
}
