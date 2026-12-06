package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.online.automation.SourceAutomation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Logger;

final class ActorEquipmentLights {
    private static final Set<String> SETTINGS = Set.of("rangeTiles", "color", "brightness", "flicker",
            "flickerSpeed", "castsShadows", "revealMode", "ownerOnly");

    private static final Logger LOG = Logger.getLogger(ActorEquipmentLights.class.getName());

    private ActorEquipmentLights() { }

    static boolean synchronize(DmProject.TokenInstance token, JsonNode sheet, double pixelsPerCell) {
        return synchronize(token, sheet, pixelsPerCell, null);
    }

    /**
     * Sets the token's character light from the sheet: the {@code tokenLight} of each active weapon (its first one) and of each
     * stored effect ({@link ActorEffectMarkers}). A token carries one character light, so the one that reaches farthest wins;
     * on a tie the earlier one (weapons before effects, in sheet order). The DM's {@code override} replaces its settings.
     */
    static boolean synchronize(DmProject.TokenInstance token, JsonNode sheet, double pixelsPerCell,
                               Campaign.ActorLightSettings override) {
        List<JsonNode> candidates = new ArrayList<>();
        if (sheet != null) for (JsonNode weapon : sheet.path("activeWeapons")) {
            SourceAutomation automation = SourceAutomation.of(weapon.path("automation"));
            // A weapon still in v1 form (a v1 light key) grants no light; it is logged, never read.
            if (automation.isLegacy()) {
                LOG.warning("No token light: " + SourceAutomation.legacyProblem(weapon.path("name").asText("A weapon")));
                continue;
            }
            if (!automation.isV2()) continue;
            // A v2 weapon marks its light with a passive tokenLight step; its settings are fields of the step.
            // Validate only a weapon that has the marker at the top level of a rule (the only place the validator allows it),
            // and never let an invalid weapon stop publishing: it is logged and grants no light.
            boolean marked = false;
            for (JsonNode rule : automation.raw().path("rules"))
                for (JsonNode candidate : rule.path("steps"))
                    marked |= "tokenLight".equals(candidate.path("type").asText());
            if (!marked) continue;
            var validation = automation.validate("weapons", weapon.path("name").asText("weapon"));
            if (!validation.valid()) {
                LOG.warning("Ignoring the token light of an invalid v2 weapon " + weapon.path("name").asText("weapon")
                        + ": " + validation.problem());
                continue;
            }
            var steps = validation.automation().steps("passive", "tokenLight");
            if (!steps.isEmpty()) candidates.add(steps.get(0).node());
        }
        candidates.addAll(ActorEffectMarkers.steps(sheet, "tokenLight"));
        double presetRange = Tuning.lightPreset("torch").rangeTiles().get();
        JsonNode torch = null;
        for (JsonNode candidate : candidates)
            if (torch == null || candidate.path("rangeTiles").asDouble(presetRange) > torch.path("rangeTiles").asDouble(presetRange))
                torch = candidate;
        JsonNode settings = null;
        if (torch != null) {
            ObjectNode step = torch.deepCopy();
            step.remove(List.of("type", "preset"));
            settings = step;
        }
        DmProject.LightSource light = null;
        if (torch != null) {
            var preset = Tuning.lightPreset("torch");
            double strength = preset.flicker().get(), speed = preset.flickerSpeed().get();
            light = DmProject.LightSource.builder().id("equipment-torch-" + token.getId())
                    .x(token.getX()).y(token.getY()).range(pixelsPerCell * preset.rangeTiles().get())
                    .color(preset.color().get())
                    .flicker(DmProject.Flicker.builder().enabled(strength > 0)
                            .strength(strength > 0 ? strength : Tuning.LIGHT_DEFAULT_FLICKER.get())
                            .speed(strength > 0 && speed > 0 ? speed : Tuning.LIGHT_DEFAULT_FLICKER_SPEED.get()).build())
                    .build();
            if (!settings.isMissingNode()) {
                validateSettings(settings);
                if (settings.has("rangeTiles")) light.setRange(pixelsPerCell * settings.get("rangeTiles").asDouble());
                if (settings.has("color")) light.setColor(settings.get("color").asText());
                if (settings.has("brightness")) light.setIntensity(settings.get("brightness").asDouble());
                if (settings.has("castsShadows")) light.setCastsShadows(settings.get("castsShadows").asBoolean());
                if (settings.has("ownerOnly")) light.setOwnerOnly(settings.get("ownerOnly").asBoolean());
                if (settings.has("revealMode"))
                    light.setRevealMode(DmProject.RevealMode.valueOf(settings.get("revealMode").asText()));
                if (settings.has("flicker")) {
                    light.getFlicker().setStrength(settings.get("flicker").asDouble());
                    light.getFlicker().setEnabled(light.getFlicker().getStrength() > 0);
                }
                if (settings.has("flickerSpeed")) light.getFlicker().setSpeed(settings.get("flickerSpeed").asDouble());
            }
            if (override != null) override.applyTo(light, pixelsPerCell);
        }
        if (Objects.equals(token.getEquipmentLight(), light)) return false;
        token.setEquipmentLight(light);
        return true;
    }

    static void validateSettings(JsonNode settings) {
        if (!settings.isObject()) throw new IllegalArgumentException("tokenLightSettings must be a group.");
        settings.fieldNames().forEachRemaining(key -> {
            if (!SETTINGS.contains(key)) throw new IllegalArgumentException("Unknown tokenLightSettings field: " + key + ".");
        });
        number(settings, "rangeTiles", 0.5, 1000);
        number(settings, "brightness", 0, 1);
        number(settings, "flicker", 0, 1);
        number(settings, "flickerSpeed", 0.05, 20);
        if (settings.has("color") && (!settings.get("color").isTextual()
                || !settings.get("color").asText().matches("#[0-9a-fA-F]{6}")))
            throw new IllegalArgumentException("tokenLightSettings.color must use #RRGGBB.");
        if (settings.has("castsShadows") && !settings.get("castsShadows").isBoolean())
            throw new IllegalArgumentException("tokenLightSettings.castsShadows must be true or false.");
        if (settings.has("ownerOnly") && !settings.get("ownerOnly").isBoolean())
            throw new IllegalArgumentException("tokenLightSettings.ownerOnly must be true or false.");
        if (settings.has("revealMode") && (!settings.get("revealMode").isTextual()
                || !Set.of("WHILE_LIT", "PERSISTENT", "NONE").contains(settings.get("revealMode").asText())))
            throw new IllegalArgumentException("tokenLightSettings.revealMode must be WHILE_LIT, PERSISTENT or NONE.");
    }

    private static void number(JsonNode settings, String key, double min, double max) {
        if (!settings.has(key)) return;
        JsonNode value = settings.get(key);
        if (!value.isNumber() || !Double.isFinite(value.asDouble()) || value.asDouble() < min || value.asDouble() > max)
            throw new IllegalArgumentException("tokenLightSettings." + key + " must be a number between " + min + " and " + max + ".");
    }
}
