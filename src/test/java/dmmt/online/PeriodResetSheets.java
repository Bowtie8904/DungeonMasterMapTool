package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.testkit.Json;

import java.util.List;
import java.util.Set;

/**
 * Test helper: a sheet of v2 test catalog sources with a spent limit of every reset period, for the scene, session and rest
 * resets. Test Reward Pool's dice (4) become Hope at a new session (3 of 6 marked, so the gain is capped) and reset to 0 there,
 * Test Tide's tokens (3) reset to 0 at a new session, Test Rest Refill Card's two pools refill only at a long rest, and Test Pool
 * Card's pool never resets. Each source has a spent counter of one period (Test Reward Pool also one of a short rest) and the
 * legacy {@code usage} map one entry per period.
 */
final class PeriodResetSheets {
    static final JsonNode REWARD = TestCatalogs.entry("classes", "test-session-class-pool-path-foundation").path("features").path(0);
    static final JsonNode TIDE = TestCatalogs.entry("communities", "test-tide-community").path("features").path(0);
    static final JsonNode REFILL = TestCatalogs.entry("domain-cards", "test-rest-refill-card");
    static final JsonNode POOL = TestCatalogs.entry("domain-cards", "test-pool-card");
    static final String REWARD_DICE = "test-reward-dice", TIDE_TOKENS = "test-tide", FLOOR = "test-refill-floor", PRESENCE = "test-refill-presence",
            KEPT = "test-pool";
    /** The session.started rule of Test Reward Pool. */
    static final String SESSION_RULE = "session-hope-reward-dice";

    private PeriodResetSheets() {
    }

    /** The sheet with every limit spent. */
    static ObjectNode sheet() {
        ObjectNode sheet = BatchRequests.character("Rester", 5, 0, 0, 3);
        sheet.putObject("proficiency").put("slots", 6).put("total", 6).put("on", 4);
        sheet.putArray("traits");
        for (String trait : List.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge"))
            sheet.withArray("traits").addObject().put("name", trait).put("mod", 0).put("marked", false);
        sheet.withArray("features").add(BatchRequests.row(REWARD, "feat-1"));
        sheet.withArray("heritage").add(BatchRequests.row(TIDE, "heritage-2"));
        sheet.withArray("loadout").add(BatchRequests.row(REFILL, "card-3")).add(BatchRequests.row(POOL, "card-4"));
        sheet.putObject("resources").put(REWARD_DICE, 4).put(TIDE_TOKENS, 3).put(FLOOR, 0).put(PRESENCE, 0).put(KEPT, 2);
        ObjectNode sources = sheet.putObject("automationState").put("version", 1).putObject("sources");
        record(sources, "feat-1", "feature", REWARD, "source", "longRest").putObject("option-reward-attack").put("used", 1).put("per", "shortRest");
        record(sources, "heritage-2", "heritage", TIDE, "source", "scene");
        record(sources, "card-3", "card", REFILL, "source", "session");
        record(sources, "card-4", "card", POOL, "source", "rest");
        sheet.set("usage", usage(Set.of("longRest", "scene", "session", "rest", "shortRest")));
        return sheet;
    }

    /** A source record of the saved automation state with one spent counter; returns its counters. */
    private static ObjectNode record(ObjectNode sources, String key, String kind, JsonNode entry, String counter, String per) {
        ObjectNode record = sources.putObject(key);
        record.putObject("source").put("kind", kind).put("name", entry.path("name").asText());
        ObjectNode counters = record.putObject("counters");
        counters.putObject(counter).put("used", 1).put("per", per);
        return counters;
    }

    /** The legacy usage map with one spent entry for each of {@code periods}. */
    static ObjectNode usage(Set<String> periods) {
        ObjectNode usage = Json.obj();
        for (String per : List.of("longRest", "scene", "session", "rest", "shortRest"))
            if (periods.contains(per)) usage.putObject("feat:Test " + per + " limit").put("used", 1).put("per", per);
        return usage;
    }

    /** The saved counters by source key that remain after resetting {@code periods}. */
    static ObjectNode counters(Set<String> periods) {
        ObjectNode out = Json.obj();
        sheet().path("automationState").path("sources").properties().forEach(source -> {
            ObjectNode kept = Json.obj();
            source.getValue().path("counters").properties().forEach(counter -> {
                if (!periods.contains(counter.getValue().path("per").asText())) kept.set(counter.getKey(), counter.getValue());
            });
            if (!kept.isEmpty()) out.set(source.getKey(), kept);
        });
        return out;
    }
}
