package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.model.DmProject;
import dmmt.service.Tuning;

import java.util.Objects;

final class ActorEquipmentLights {
    private ActorEquipmentLights() { }

    static boolean synchronize(DmProject.TokenInstance token, JsonNode sheet, double pixelsPerCell) {
        boolean torch = false;
        if (sheet != null) for (JsonNode weapon : sheet.path("activeWeapons"))
            if ("torch".equals(weapon.path("automation").path("tokenLight").asText())) torch = true;
        DmProject.LightSource light = null;
        if (torch) {
            var preset = Tuning.lightPreset("torch");
            double strength = preset.flicker().get(), speed = preset.flickerSpeed().get();
            light = DmProject.LightSource.builder().id("equipment-torch-" + token.getId())
                    .x(token.getX()).y(token.getY()).range(pixelsPerCell * preset.rangeTiles().get())
                    .color(preset.color().get())
                    .flicker(DmProject.Flicker.builder().enabled(strength > 0)
                            .strength(strength > 0 ? strength : Tuning.LIGHT_DEFAULT_FLICKER.get())
                            .speed(strength > 0 && speed > 0 ? speed : Tuning.LIGHT_DEFAULT_FLICKER_SPEED.get()).build())
                    .build();
        }
        if (Objects.equals(token.getEquipmentLight(), light)) return false;
        token.setEquipmentLight(light);
        return true;
    }
}
