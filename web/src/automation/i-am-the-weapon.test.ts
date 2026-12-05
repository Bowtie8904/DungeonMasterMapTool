// "I Am The Weapon": a feature gives its generated weapon's +1 Evasion as the generatedWeapon step's own modifier, and the
// sheet shows that modifier as a display-only buff named after the granting feature. A legacy held buff (source "Brawler
// unarmed weapon", which old stored characters carry) is removed, so the buff shown is the one the generated weapon gives and
// the Evasion bonus counts once. The feature is the test feature modelled on it (`test-class-unarmed-path-foundation`).
import { describe, expect, it } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { syncAutomationState } from '../daggerheart/automation-state';
import type { CompendiumEntry } from '../daggerheart/compendium';
import { emptyCharacter, type CharacterSheet, type Weapon } from '../daggerheart/data';
import { derivedStats, statBreakdown, syncDerived } from '../daggerheart/engine';
import { GENERATED_WEAPON_EFFECT, grantedWeaponName, V1_EFFECT_SOURCE } from '../daggerheart/generated-weapon';
import type { Step } from './schema';

const feature = () => structuredClone(testEntry<CompendiumEntry & { features: CompendiumEntry[] }>('classes', 'test-class-unarmed-path-foundation').features[0]);
const step = () => (feature().automation as { rules: Array<{ steps: Step[] }> }).rules[0].steps
  .find(item => item.type === 'generatedWeapon') as Extract<Step, { type: 'generatedWeapon' }>;
const bonus = () => (step().steps!.find(item => item.type === 'modify') as { value: number }).value;

/** A character with the feature and, like an old stored character, the legacy held buff of the same name. */
function sheet(): CharacterSheet {
  const c = emptyCharacter('Bram');
  c.mancer = { done: true };
  const { name, text, automation } = feature();
  c.features.push({ name, text: text ?? '', source: 'Subclass foundation - Test Class: Unarmed Path', automation } as never);
  c.effects.push({ id: 'held', name, kind: 'buff', text: 'Legacy text', until: 'manual', source: V1_EFFECT_SOURCE } as never);
  expect(syncAutomationState(c)).toBeUndefined();
  syncDerived(c);
  return c;
}

const weaponBuff = (c: CharacterSheet) => c.effects.filter(effect => effect.name === feature().name)
  .map(({ id, name, kind, until }) => ({ id, name, kind, until }));
const dagger: Weapon = { name: 'Dagger', slot: 'Primary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd8+1', hands: 1, tier: 1 };

describe('I Am The Weapon', () => {
  const expectedBuff = () => [{ id: GENERATED_WEAPON_EFFECT, name: feature().name, kind: 'buff', until: 'manual' }];

  it('replaces the legacy held buff with the generated weapon\'s display buff and counts the Evasion once', () => {
    const c = sheet();
    expect(grantedWeaponName(feature().automation)).toBe(step().name);
    expect(c.activeWeapons.map(weapon => weapon.name)).toEqual([step().name]);
    expect(c.effects.some(effect => effect.source === V1_EFFECT_SOURCE)).toBe(false);
    expect(weaponBuff(c)).toEqual(expectedBuff());
    const buff = c.effects.find(effect => effect.id === GENERATED_WEAPON_EFFECT)!;
    expect(buff.text).toContain(step().name);
    expect(statBreakdown(c).evasion.filter(part => part.label === feature().name).map(part => part.value)).toEqual([bonus()]);
    // The buff is display only: it carries no modifiers or automation, so no fold counts it.
    expect((buff as { modifiers?: unknown }).modifiers).toBeUndefined();
    expect((buff as { automation?: unknown }).automation).toBeUndefined();
    const withWeapon = derivedStats(c).evasion;
    // Equipping a real weapon ends the weapon, its bonus and its buff; unequipping brings them back.
    c.activeWeapons.push(structuredClone(dagger));
    syncDerived(c);
    expect(derivedStats(c).evasion).toBe(withWeapon - bonus());
    expect(weaponBuff(c)).toEqual([]);
    c.activeWeapons = [];
    syncDerived(c);
    expect(derivedStats(c).evasion).toBe(withWeapon);
    expect(weaponBuff(c)).toEqual(expectedBuff());
  });
});
