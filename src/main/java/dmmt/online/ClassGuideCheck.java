package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.HostActor;

import java.util.List;

/**
 * Validation of a class entry's optional {@code guide}: the Character Mancer's suggested traits (by trait name), starting
 * gear (by weapon and armor entry id, or {@code primaryGranted} for the weapon the class's own generatedWeapon step grants),
 * class items and question prompts. Every field is optional; unknown fields are refused so a misspelt one is not silently
 * ignored. A problem throws {@link CatalogFiles.Rejected} with status 400.
 */
final class ClassGuideCheck {
    private static final List<String> GEAR = List.of("primary", "secondary", "armor");
    private static final List<String> TEXT_LISTS = List.of("classItems", "background", "connections");
    private static final List<String> FIELDS = List.of("traits", "primary", "primaryGranted", "secondary", "armor",
            "classItems", "background", "connections");

    private ClassGuideCheck() { }

    static void validate(JsonNode guide) {
        if (!guide.isObject()) throw rejected("guide must be a group.");
        for (var field : guide.properties())
            if (!FIELDS.contains(field.getKey()))
                throw rejected("guide." + field.getKey() + " is not a guide field (" + String.join(", ", FIELDS) + ").");
        if (guide.has("traits")) {
            JsonNode traits = guide.path("traits");
            boolean valid = traits.isObject();
            for (var trait : traits.properties())
                valid &= HostActor.TRAITS.contains(trait.getKey()) && trait.getValue().isIntegralNumber()
                        && trait.getValue().canConvertToInt() && Math.abs(trait.getValue().asInt()) <= 100;
            if (!valid) throw rejected("guide.traits must give whole numbers for the traits "
                    + String.join(", ", HostActor.TRAITS) + ".");
        }
        for (String key : GEAR)
            if (guide.has(key) && !(guide.path(key).isTextual() && guide.path(key).asText().matches("[a-zA-Z0-9_-]{1,128}")))
                throw rejected("guide." + key + " must be an entry id.");
        if (guide.has("primaryGranted") && !guide.path("primaryGranted").isBoolean())
            throw rejected("guide.primaryGranted must be true or false.");
        if (guide.path("primaryGranted").asBoolean() && guide.has("primary"))
            throw rejected("guide.primary and guide.primaryGranted cannot both suggest the primary weapon.");
        for (String key : TEXT_LISTS) {
            if (!guide.has(key)) continue;
            JsonNode list = guide.path(key);
            boolean valid = list.isArray();
            for (JsonNode text : list) valid &= text.isTextual() && !text.asText().isBlank();
            if (!valid) throw rejected("guide." + key + " must be a list of nonblank texts.");
        }
    }

    private static CatalogFiles.Rejected rejected(String message) {
        return new CatalogFiles.Rejected(400, message);
    }
}
