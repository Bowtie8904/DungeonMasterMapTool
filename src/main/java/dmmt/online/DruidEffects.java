package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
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

    static boolean hasEffect(ObjectNode sheet, String name) {
        for (JsonNode effect : sheet.path("effects"))
            if (name.equals(effect.path("name").asText())) return true;
        return false;
    }

    /**
     * The Earth aura grant of the druid {@code id} (task M2: a v2 effect instance): an optional before-roll option of Strength rolls,
     * +1, in the selection group {@code earth-aura}, so several auras never stack. {@code earthAuraGrant} and {@code sourceActorId} are
     * host instance data: this synchronization adds and removes the grant with the druid's aura and channel.
     */
    static ObjectNode earthGrant(String id) {
        String name = "Elemental Aura: Earth - Strength";
        ObjectNode effect = JsonNodeFactory.instance.objectNode();
        effect.put("id", "earth-aura-" + id).put("key", name).put("name", name).put("kind", "buff").put("stacking", "replaceKey")
                .put("text", "Select +1 Strength only while within Close range of the druid. Multiple Earth auras do not stack.");
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject();
        rule.put("id", "option-strength").put("label", "Earth aura: +1 Strength (within Close range)");
        rule.putObject("trigger").put("type", "roll").put("phase", "before").put("on", "trait:Strength").put("activation", "optional")
                .put("audience", "self").put("scope", "any");
        rule.putArray("steps").addObject().put("type", "rollModifier").put("value", 1);
        rule.put("description", "Select only while within Close range of the granting druid.");
        rule.putObject("presentation").put("mergeRollModifier", true).put("optionId", "strength").put("selectionGroup", "earth-aura");
        effect.put("until", "manual").put("source", "Elemental Aura: Earth").put("sourceActorId", id).put("earthAuraGrant", true);
        return effect;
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
                // Task M2: a grant saved in v1's shape (no v2 automation) is replaced by the v2 instance below.
                if (effect.path("earthAuraGrant").asBoolean() && (!sources.contains(effect.path("sourceActorId").asText())
                        || !effect.path("automation").isObject())) effects.remove(i);
            }
            for (String id : sources) {
                boolean exists = false;
                for (JsonNode effect : effects)
                    if (effect.path("earthAuraGrant").asBoolean() && id.equals(effect.path("sourceActorId").asText())) exists = true;
                if (exists) continue;
                effects.add(earthGrant(id));
            }
        }
    }
}
