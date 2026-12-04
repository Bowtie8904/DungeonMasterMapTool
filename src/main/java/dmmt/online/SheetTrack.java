package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A core track of a saved sheet: {@code <field>.on} is the marked amount (for Hope, the Hope held) and {@code <field>.slots}
 * its maximum. Reads take a missing or non-numeric value as 0, as {@link JsonNode#asInt()} does.
 */
enum SheetTrack {
    HP("hp"),
    STRESS("stress"),
    HOPE("hope"),
    ARMOR("armorTrack");

    /** The sheet field holding the track. */
    final String field;

    SheetTrack(String field) {
        this.field = field;
    }

    /** The marked amount ({@code on}). */
    int marked(JsonNode sheet) {
        return sheet.path(field).path("on").asInt();
    }

    /** The maximum ({@code slots}). */
    int slots(JsonNode sheet) {
        return sheet.path(field).path("slots").asInt();
    }

    /** The slots not marked. */
    int free(JsonNode sheet) {
        return slots(sheet) - marked(sheet);
    }

    /** Sets the marked amount, creating the track object when the sheet has none. */
    void setMarked(ObjectNode sheet, int value) {
        sheet.withObject("/" + field).put("on", value);
    }
}
