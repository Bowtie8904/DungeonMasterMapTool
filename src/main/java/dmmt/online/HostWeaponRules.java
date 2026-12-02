package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;

import java.util.ArrayList;
import java.util.List;

/**
 * Host reads of a weapon's converted automation fields through the P4 accessor (task R2): {@code alternateProfiles}
 * (v2 {@code weaponProfile}), {@code reloading} (v2 {@code reloading}) and the damage pools of {@code Automation.damage} and
 * {@code EffectDef.damage} (v2 {@code damageRules}). The v1 branch of each read is the host's read before R2; the v2 branch
 * reads the passive operations of the runnable v2 sources of the sheet's fold ({@link PassiveStatFold#passiveOperations}),
 * which a weapon reaches as a sheet row with an instance ID (its stored copy is the catalog copy after hydration, see
 * {@code OnlineSessionServer.preferCatalogCopies}).
 */
final class HostWeaponRules {
    private HostWeaponRules() { }

    /** An alternate statistics profile of a weapon: its label, range and damage dice text ({@code NdS[+B]}). */
    record Profile(String label, String range, String damage) { }

    /** A weapon's reload check: the dice text ({@code 1d6}) and the failing face. */
    record Reloading(String dice, int fail) { }

    /** A weapon's alternate profiles (v1 {@code alternateProfiles}, v2 {@code weaponProfile} steps), in order. */
    static List<Profile> profiles(SourceAutomation automation, JsonNode weapon, PassiveStatFold fold) {
        List<Profile> out = new ArrayList<>();
        if (automation.isV1()) {
            for (JsonNode profile : automation.v1().path("alternateProfiles"))
                out.add(new Profile(profile.path("label").asText(), profile.path("range").asText(null), profile.path("damage").asText(null)));
            return out;
        }
        for (PassiveStatFold.PassiveOperation operation : weaponOperations(automation, weapon, fold, "weaponProfile")) {
            JsonNode step = operation.operation();
            out.add(new Profile(step.path("label").asText(), step.path("range").asText(null), dice(step.path("damage"))));
        }
        return out;
    }

    /** The weapon's reload check (v1 {@code reloading}, else the first v2 {@code reloading} step), or null without one. */
    static Reloading reloading(SourceAutomation automation, JsonNode weapon, PassiveStatFold fold) {
        if (automation.isV1()) {
            JsonNode reloading = automation.v1().path("reloading");
            return reloading.isObject() ? new Reloading(reloading.path("dice").asText("1d6"), reloading.path("fail").asInt(1)) : null;
        }
        for (PassiveStatFold.PassiveOperation operation : weaponOperations(automation, weapon, fold, "reloading"))
            return new Reloading(dice(operation.operation().path("dice")), operation.operation().path("fail").asInt(1));
        return null;
    }

    /**
     * The damage-die sizes a weapon declares for an attack-linked {@code damageDie:N} tag: v1 roll options' {@code damageDie},
     * v2 the {@code damageDie} of the weapon's before-roll rules' {@code outgoingDamage} steps.
     */
    static List<String> declaredDamageDice(SourceAutomation automation, String name) {
        List<String> out = new ArrayList<>();
        if (automation.isV1()) {
            for (JsonNode option : automation.v1().path("rollOptions")) out.add(option.path("damageDie").asText());
            return out;
        }
        if (!automation.isV2()) return out;
        SourceAutomation.Validation validation = automation.validate("weapons", name);
        if (!validation.valid()) return out; // an invalid v2 weapon declares nothing, as in the browser
        for (SourceAutomation.Step step : validation.automation().steps("roll", "outgoingDamage"))
            if (step.node().has("damageDie")) out.add(step.node().path("damageDie").asText());
        return out;
    }

    /** The v2 damage pools of a weapon damage roll: one per passive {@code damageRules} operation that adds to the pool. */
    record Pool(int extraDice, int dropLowest, boolean maximumOnes, boolean proficiencyOnly) { }

    /**
     * {@code passiveDamagePools} in surfaces.ts: the {@code damageRules} operations of every runnable v2 source except weapons
     * other than {@code weapon} (by its instance ID), leaving out rules that only offer the damage type choice.
     */
    static List<Pool> v2DamagePools(JsonNode weapon, PassiveStatFold fold) {
        String instance = weapon == null ? null : weapon.path("instanceId").asText(null);
        List<Pool> out = new ArrayList<>();
        for (PassiveStatFold.PassiveOperation operation : fold.passiveOperations("damageRules",
                (key, kind) -> !"weapon".equals(kind) || key.equals(instance))) {
            JsonNode step = operation.operation();
            boolean pool = false;
            for (String field : List.of("extraDice", "dropLowest", "maximumOnes", "proficiencyOnly", "onesAs", "onesBonus", "explode", "label"))
                pool |= step.has(field);
            if (!pool) continue;
            out.add(new Pool(step.path("extraDice").asInt(0), step.path("dropLowest").asInt(0),
                    step.path("maximumOnes").asBoolean(), step.path("proficiencyOnly").asBoolean()));
        }
        return out;
    }

    private static List<PassiveStatFold.PassiveOperation> weaponOperations(SourceAutomation automation, JsonNode weapon,
                                                                             PassiveStatFold fold, String type) {
        if (!automation.isV2()) return List.of();
        // As collectPassive in the browser, a weapon whose v2 source cannot run (invalid, no instance ID yet, a stale stored
        // copy beside a v2 catalog copy) contributes nothing: the attack proceeds without its reload check or profiles.
        JsonNode stored = weapon.get("automation");
        if (!automation.validate("weapons", weapon.path("name").asText("weapon")).valid() || !SourceAutomation.of(stored).isV2())
            return List.of();
        String key = fold.sourceKey(stored);
        if (key == null) return List.of();
        return fold.passiveOperations(type, (source, kind) -> source.equals(key));
    }

    /** Dice text of an evaluated v2 dice record {@code {count, sides, bonus?}}. */
    static String dice(JsonNode dice) {
        String text = dice.path("count").asInt() + "d" + dice.path("sides").asInt();
        int bonus = dice.path("bonus").asInt(0);
        return bonus == 0 ? text : text + (bonus > 0 ? "+" : "") + bonus;
    }
}
