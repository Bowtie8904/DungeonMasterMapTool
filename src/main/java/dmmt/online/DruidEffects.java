package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Source-linked Earth aura options are campaign-wide; distance remains player-confirmed. */
final class DruidEffects {
    private DruidEffects() {}

    static void normalize(ObjectNode sheet) {
        if (!(sheet.path("effects") instanceof ArrayNode effects)) return;
        boolean changed;
        do {
            changed = false;
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                boolean missingParent = effect.has("requiresEffect") && !hasEffect(sheet, effect.path("requiresEffect").asText());
                // v1 Beastform effects and v2 transformation forms (task J1, Effect.transformation) end at the last Hit Point.
                boolean lastHp = (effect.path("beastform").asBoolean() || effect.path("transformation").isObject())
                        && sheet.path("hp").path("slots").asInt() > 0
                        && sheet.path("hp").path("on").asInt() >= sheet.path("hp").path("slots").asInt();
                if (missingParent || lastHp) {
                    effects.remove(i);
                    changed = true;
                }
            }
        } while (changed);
    }

    /**
     * Task I7, v2 branch of v1's {@code channelElement} (druid.ts): a v2 channel action applies its channel effect through the
     * G1 batch with the tags {@code channel:<element>} (the v2 Elemental Dominion benefits are host watch rules on that tag), so
     * the benefits of v1 features (a sheet whose Dominion features stay v1) are linked here, as v1 links them: for each channel
     * effect with a stored {@code channel:<element>} tag that the previous sheet did not hold (by ID), every active v1 feature
     * whose {@code channelBenefit.element} is that element adds its benefit effect with {@code requiresEffect} set to the channel
     * effect's name, through v1's {@code addEffect} rules. A v1 channel effect (no stored tags) is linked by v1's browser path.
     */
    static void linkLegacyChannelBenefits(ObjectNode sheet, JsonNode previous, java.util.function.Supplier<java.util.Set<String>> disabled) {
        if (!(sheet.path("effects") instanceof ArrayNode effects)) return;
        List<JsonNode> channels = new ArrayList<>();
        for (JsonNode effect : effects) if (effect.path("tags").isArray()) channels.add(effect);
        if (channels.isEmpty()) return;
        java.util.Set<String> held = new java.util.HashSet<>();
        if (previous != null) for (JsonNode effect : previous.path("effects")) held.add(effect.path("id").asText());
        channels.removeIf(effect -> held.contains(effect.path("id").asText()));
        java.util.Set<String> disabledActors = channels.isEmpty() ? java.util.Set.of() : disabled.get();
        for (JsonNode channel : channels) {
            String element = null;
            for (JsonNode tag : channel.path("tags"))
                if (tag.isTextual() && tag.textValue().startsWith("channel:")) element = tag.textValue().substring("channel:".length());
            if (element == null || !channel.path("name").isTextual()) continue;
            for (JsonNode feature : legacyFeatures(sheet, disabledActors)) {
                JsonNode benefit = feature.path("automation").path("channelBenefit");
                if (!benefit.isObject() || !element.equals(benefit.path("element").asText(null)) || !benefit.path("effect").isObject()) continue;
                ObjectNode definition = ((ObjectNode) benefit.path("effect")).deepCopy();
                definition.put("requiresEffect", channel.path("name").textValue());
                addLegacyEffect(sheet, definition, feature.path("name").asText(null));
            }
        }
    }

    /** v1 {@code activeFeatures(c)} without companion training (no companion option carries a channel benefit). */
    private static List<JsonNode> legacyFeatures(ObjectNode sheet, java.util.Set<String> disabledActors) {
        List<JsonNode> features = new ArrayList<>();
        sheet.path("features").forEach(features::add);
        for (JsonNode effect : sheet.path("effects"))
            if (!disabledActors.contains(effect.path("sourceActorId").asText(""))) effect.path("features").forEach(features::add);
        return features;
    }

    /** v1 {@code addEffect}: the group's other effects and the first same-named effect go (DM-managed ones stay). */
    private static void addLegacyEffect(ObjectNode sheet, ObjectNode definition, String source) {
        ArrayNode effects = sheet.withArray("effects");
        String group = definition.path("group").asText("");
        for (int i = effects.size() - 1; i >= 0; i--)
            if (!group.isEmpty() && !effects.get(i).path("dmManaged").asBoolean() && group.equals(effects.get(i).path("group").asText(null)))
                effects.remove(i);
        String name = definition.path("name").asText();
        for (int i = 0; i < effects.size(); i++)
            if (!effects.get(i).path("dmManaged").asBoolean() && name.equals(effects.get(i).path("name").asText(null))) {
                effects.remove(i);
                break;
            }
        if (!definition.has("until")) definition.put("until", "manual");
        if (!definition.path("modifiers").isArray()) definition.putArray("modifiers");
        definition.put("id", "e" + java.util.UUID.randomUUID());
        if (source != null) definition.put("source", source);
        effects.add(definition);
    }

    static boolean hasEffect(ObjectNode sheet, String name) {
        for (JsonNode effect : sheet.path("effects"))
            if (name.equals(effect.path("name").asText())) return true;
        return false;
    }

    static void synchronizeEarth(Map<String, ObjectNode> sheets) {
        sheets.values().forEach(DruidEffects::normalize);
        List<String> sources = new ArrayList<>();
        sheets.forEach((id, sheet) -> {
            if (hasEffect(sheet, "Elemental Aura: Earth") && hasEffect(sheet, "Channeling: Earth")) sources.add(id);
        });
        for (ObjectNode sheet : sheets.values()) {
            if (sources.isEmpty() && !sheet.path("effects").isArray()) continue;
            ArrayNode effects = sheet.withArray("effects");
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                if (effect.path("earthAuraGrant").asBoolean() && !sources.contains(effect.path("sourceActorId").asText())) effects.remove(i);
            }
            for (String id : sources) {
                boolean exists = false;
                for (JsonNode effect : effects)
                    if (effect.path("earthAuraGrant").asBoolean() && id.equals(effect.path("sourceActorId").asText())) exists = true;
                if (exists) continue;
                ObjectNode effect = effects.addObject();
                effect.put("id", "earth-aura-" + id).put("name", "Elemental Aura: Earth - Strength")
                        .put("kind", "buff").put("until", "manual").put("earthAuraGrant", true)
                        .put("sourceActorId", id).put("source", "Elemental Aura: Earth")
                        .put("text", "Select +1 Strength only while within Close range of the druid. Multiple Earth auras do not stack.");
                effect.putArray("rollOptions").addObject().put("id", "strength")
                        .put("label", "Earth aura: +1 Strength (within Close range)")
                        .put("roll", "trait:Strength").put("value", 1).put("exclusive", "earth-aura")
                        .put("description", "Select only while within Close range of the granting druid.");
            }
        }
    }
}
