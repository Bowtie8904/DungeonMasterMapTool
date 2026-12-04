package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Read model of the acting actor, mirroring {@code ActorSnapshot} and {@code actorRecord} in evaluate.ts (without
 * effects, which the host answers through {@link SheetQueries#hasEffect}). {@code stats} are derived totals supplied
 * by the caller and read lazily one value at a time, so a passive modifier can read another derived stat without
 * computing every stat (task P3 computes them).
 */
public record HostActor(String id, String name, double level, double tier, boolean hasSpellcast, double baseProficiency, double baseSpellcast,
                        Map<String, Double> baseTraits, Stats stats, Track hp, Track stress, Track armor,
                        double hopeCurrent, double hopeMax, Supplier<Track> scars, Supplier<Track> permanentHp,
                        Supplier<Double> gold, Supplier<Track> companionStress, Supplier<List<String>> effectKeys) {
    /** Trait names in schema order. */
    public static final List<String> TRAITS = List.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge");

    public HostActor {
        baseTraits = Map.copyOf(baseTraits);
    }

    /** Derived totals; each method is called only when an expression reads that value. */
    public interface Stats {
        double proficiency();
        double spellcast();
        double evasion();
        double armorScore();
        double majorThreshold();
        double severeThreshold();
        double trait(String name);
    }

    /** A marked track. {@code scars} and {@code permanentHp} (task N1) are suppliers, read only when an expression reads them. */
    public record Track(double marked, double max) { }

    /** The actor's fields as a runtime record ({@code actorRecord}). */
    public HostValues.Fields fields() {
        Map<String, Object> base = new LinkedHashMap<>();
        base.put("proficiency", baseProficiency);
        base.put("spellcast", baseSpellcast);
        base.put("traits", traitRecord(baseTraits));
        Map<String, Supplier<Object>> derived = new LinkedHashMap<>();
        derived.put("proficiency", stats::proficiency);
        derived.put("spellcast", stats::spellcast);
        derived.put("evasion", stats::evasion);
        derived.put("armorScore", stats::armorScore);
        derived.put("majorThreshold", stats::majorThreshold);
        derived.put("severeThreshold", stats::severeThreshold);
        derived.put("traits", () -> {
            Map<String, Supplier<Object>> traits = new LinkedHashMap<>();
            for (String trait : TRAITS) traits.put(trait, () -> stats.trait(trait));
            return HostValues.lazy(traits);
        });
        Map<String, Supplier<Object>> tracks = new LinkedHashMap<>();
        tracks.put("hp", () -> marked(hp));
        tracks.put("stress", () -> marked(stress));
        tracks.put("armor", () -> marked(armor));
        Map<String, Object> hope = new LinkedHashMap<>();
        hope.put("current", hopeCurrent);
        hope.put("max", hopeMax);
        tracks.put("hope", () -> HostValues.record(hope));
        tracks.put("scars", () -> marked(scars.get()));
        tracks.put("permanentHp", () -> marked(permanentHp.get()));
        // The character's coins (task N2): an amount without a maximum.
        tracks.put("gold", () -> HostValues.record(Map.of("current", gold.get())));
        // Task J2: the companion's Stress, only while a source declares a companion and the companion exists.
        tracks.put("companionStress", () -> marked(companionStress.get()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", name);
        out.put("level", level);
        out.put("tier", tier);
        out.put("hasSpellcast", hasSpellcast);
        out.put("base", HostValues.record(base));
        out.put("stats", HostValues.lazy(derived));
        out.put("tracks", HostValues.lazy(tracks));
        // Task K7: the keys of the effects the actor holds, as `actorRecord` lists them.
        out.put("effectKeys", List.copyOf(effectKeys.get()));
        return HostValues.record(out);
    }

    private static HostValues.Fields traitRecord(Map<String, Double> traits) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String trait : TRAITS) out.put(trait, traits.get(trait));
        return HostValues.record(out);
    }

    private static HostValues.Fields marked(Track track) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("marked", track.marked());
        out.put("max", track.max());
        out.put("available", Math.max(0, track.max() - track.marked()));
        return HostValues.record(out);
    }

    /**
     * The read model of a saved sheet, as {@code sheetActor} in dispatch.ts builds it from a browser-normalized sheet.
     * A required field that is missing or not a number fails with a {@code value} error instead of defaulting.
     */
    public static HostActor fromSheet(JsonNode sheet, String id, Stats stats) {
        String spellcast = null;
        boolean hasSpellcast = false;
        for (JsonNode trait : sheet.path("traits")) {
            if (Js.truthy(trait.get("spellcast"))) {
                // As dispatch.ts: a missing or empty spellcast trait name is falsy, so the base spellcast is 0, but the actor
                // has a Spellcast trait whenever the name is not undefined (`spellcast !== undefined`, task R2).
                hasSpellcast = trait.has("name");
                if (Js.truthy(trait.get("name"))) spellcast = SheetQueries.text(trait.get("name"), "traits[].name");
                break;
            }
        }
        Map<String, Double> traits = new LinkedHashMap<>();
        for (String trait : TRAITS) traits.put(trait, baseTrait(sheet, trait));
        double level = number(sheet, "level");
        return new HostActor(id, SheetQueries.text(sheet.get("name"), "name"), level, tierOf(level), hasSpellcast,
                number(sheet.path("proficiency"), "proficiency.on", "on"), spellcast == null ? 0 : baseTrait(sheet, spellcast),
                traits, stats, track(sheet, "hp"), track(sheet, "stress"), track(sheet, "armorTrack"),
                number(sheet.path("hope"), "hope.on", "on"), number(sheet.path("hope"), "hope.slots", "slots"),
                // As dispatch.ts: scars count against the Hope total, permanently marked HP against the HP slots;
                // an absent saved count is 0 ("?? 0" in the sheet code).
                () -> new Track(count(sheet, "scars", id), hopeTotal(sheet)),
                () -> new Track(count(sheet, "permanentHp", id), number(sheet.path("hp"), "hp.slots", "slots")),
                // Gold (task N2): an absent or null saved amount is 0, as the sheet code reads it.
                () -> count(sheet, "gold", id),
                () -> companionStress(sheet, id),
                () -> effectKeys(sheet));
    }

    /** Task K7: the key of each effect of the sheet (a v1 effect's name), as dispatch.ts lists the snapshot's effects. */
    public static List<String> effectKeys(JsonNode sheet) {
        List<String> keys = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) {
            JsonNode key = effect.get("key");
            keys.add(key != null && key.isTextual() && !key.textValue().isEmpty() ? key.textValue() : effect.path("name").asText(""));
        }
        return keys;
    }

    /**
     * Task J2 (dispatch.ts {@code companionStress}): the companion's marked Stress and Stress slots while a source declares a
     * companion and the companion exists; otherwise reading the track fails as an absent optional track.
     */
    public static Track companionStress(JsonNode sheet, String id) {
        JsonNode stress = sheet.path("companion").get("stress");
        if (CompanionDeclarations.rules(sheet) == null || !Js.truthy(sheet.get("companion")) || !Js.truthy(stress))
            throw new EvaluationException("reference", "The companionStress track of actor \"" + id + "\" is not available");
        return new Track(number(stress, "companion.stress.on", "on"), number(stress, "companion.stress.slots", "slots"));
    }

    /** {@code tierOf} in data.ts. */
    public static double tierOf(double level) {
        if (level <= 1) return 1;
        if (level <= 4) return 2;
        if (level <= 7) return 3;
        return 4;
    }

    /** The first trait row with this name's {@code mod}, or 0 when there is none ({@code ?? 0}). */
    private static double baseTrait(JsonNode sheet, String name) {
        for (JsonNode trait : sheet.path("traits")) {
            if (trait.path("name").isTextual() && trait.path("name").textValue().equals(name)) {
                JsonNode mod = trait.get("mod");
                if (mod == null || mod.isNull()) return 0;
                if (!mod.isNumber()) throw new EvaluationException("value", "Sheet field traits[" + name + "].mod must be a number");
                return mod.doubleValue();
            }
        }
        return 0;
    }

    private static Track track(JsonNode sheet, String field) {
        JsonNode track = sheet.path(field);
        return new Track(number(track, field + ".on", "on"), number(track, field + ".slots", "slots"));
    }

    private static double number(JsonNode sheet, String field) {
        return number(sheet, field, field);
    }

    /** The Hope total scars count against: the saved number truncated to a whole number, else 6 ({@code DeathMoves.hopeTotal}). */
    private static double hopeTotal(JsonNode sheet) {
        JsonNode total = sheet.path("hope").get("total");
        return total != null && total.isNumber() ? Math.max(0, (int) total.doubleValue()) : 6;
    }

    /**
     * An optional core pool count: absent or null reads as 0. Any other non-number makes the track unavailable, as
     * dispatch.ts leaves it out of the snapshot, so reading it fails with the same {@code reference} error.
     */
    private static double count(JsonNode sheet, String field, String id) {
        JsonNode value = sheet.get(field);
        if (value == null || value.isNull()) return 0;
        if (!value.isNumber()) throw new EvaluationException("reference", "The " + field + " track of actor \"" + id + "\" is not available");
        return value.doubleValue();
    }

    private static double number(JsonNode object, String where, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isNumber()) throw new EvaluationException("value", "Sheet field " + where + " must be a number");
        return value.doubleValue();
    }
}
