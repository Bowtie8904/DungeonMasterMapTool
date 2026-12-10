package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Machine markers of the chat report messages (protocol, not texts). Clients and the host recognise a report by the
 * first line of its text ({@code web/src/daggerheart/action-summary.ts}, {@code rest-summary.ts}, {@code damage-summary.ts}); the
 * browser never shows that line and renders its own banner instead. Changing a marker breaks older peers, so markers stay out of
 * {@code texts.json}. Shown wording around them (report titles, lines) is display text.
 */
public final class ChatReportMarkers {
    /** First line of an action report ("ACTION USED" card). */
    public static final String ACTION = "ACTION USED";
    /** First line of a short-rest report. */
    public static final String SHORT_REST = "SHORT REST";
    /** First line of a long-rest report. */
    public static final String LONG_REST = "LONG REST";
    /** First line of a damage report. */
    public static final String DAMAGE = "DAMAGE TAKEN";
    /**
     * Message flag of an action report that records a death move (the browser shows the "Death move" banner). Messages of older
     * hosts lack it; their titles start with {@link #LEGACY_DEATH_MOVE_TITLE_PREFIX}.
     */
    public static final String DEATH_MOVE_REPORT = "deathMoveReport";
    /** The death-move title prefix that older clients and stored history recognise a death-move report by. */
    public static final String LEGACY_DEATH_MOVE_TITLE_PREFIX = "Death move - ";

    private ChatReportMarkers() { }

    /** An action report message text: marker, title, actor name and one bullet line per report line. */
    public static String actionReport(String title, String actorName, List<String> lines) {
        StringBuilder text = new StringBuilder(ACTION).append('\n').append(title).append('\n').append(actorName);
        for (String line : lines) text.append("\n• ").append(line);
        return text.toString();
    }

    /** Whether a chat message's text is a short-rest report (its marker line). */
    public static boolean isShortRestReport(String text) {
        return text.startsWith(SHORT_REST + "\n");
    }

    /** Whether a chat message's text is a short- or long-rest report (its marker line). */
    public static boolean isRestReport(String text) {
        return isShortRestReport(text) || text.startsWith(LONG_REST + "\n");
    }

    /** Whether a chat message is an action report that records a death move: the flag, or the title form of older hosts. */
    public static boolean isDeathMoveReport(JsonNode message) {
        if (message.path(DEATH_MOVE_REPORT).asBoolean(false)) return true;
        String[] lines = message.path("text").asText("").split("\n", 3);
        return lines.length >= 2 && ACTION.equals(lines[0]) && lines[1].startsWith(LEGACY_DEATH_MOVE_TITLE_PREFIX);
    }
}
