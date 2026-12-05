import { describe, expect, it } from 'vitest';
import { unsupportedEffectAutomation } from '../automation/catalog';
import { syncAutomationState } from './automation-state';
import { emptyCharacter } from './data';
import { applyRest, syncDerived } from './engine';
import { availableMitigations, computeDamage } from './damage';
import FIXTURES from '../test-support/fixtures/daggerheart/dm-effect-protection.json';

// Managed effects with modifiers or mitigation are stored as effect instances (frozen in test-support/fixtures/daggerheart/dm-effect-protection.json).
const instance = (name: keyof typeof FIXTURES): never => structuredClone(FIXTURES[name]) as never;

describe('DM-managed effect protection', () => {
  it('still expires a managed effect at the applicable rest', () => {
    const character = emptyCharacter('Hero');
    character.effects.push({ id: 'dm-1', name: 'Ward', kind: 'buff', until: 'longRest', dmManaged: true });
    applyRest(character, 'short');
    expect(character.effects.some(effect => effect.id === 'dm-1')).toBe(true);
    applyRest(character, 'long');
    expect(character.effects.some(effect => effect.id === 'dm-1')).toBe(false);
  });

  it('applies passive managed resistance only to the matching damage type', () => {
    const character = emptyCharacter('Hero');
    character.effects.push(instance('ward'));
    expect(syncAutomationState(character)).toBeUndefined();
    const options = availableMitigations(character);
    const input = { damage: 11, armor: false, selected: new Set<string>() };
    expect(computeDamage(character, options, { ...input, type: 'magic' }).damage).toBe(6);
    expect(computeDamage(character, options, { ...input, type: 'physical' }).damage).toBe(11);
  });

  it('applies HP and Stress capacity effects and restores the base on expiry', () => {
    const character = emptyCharacter('Hero');
    character.hp = { total: 12, slots: 6, on: 6 };
    character.stress = { total: 12, slots: 6, on: 2 };
    character.effects.push(instance('vigor'));
    expect(syncAutomationState(character)).toBeUndefined();
    syncDerived(character);
    syncDerived(character);
    expect([character.hp.slots, character.stress.slots, character.stress.on]).toEqual([8, 3, 2]);
    applyRest(character, 'short');
    expect([character.hp.slots, character.hp.on, character.stress.slots, character.capacityApplied]).toEqual([6, 6, 6, undefined]);
  });

  // The effects page shows UNSUPPORTED_AUTOMATION for any stored effect with automation in a version-1 field, not only `actions`.
  it('recognizes every stored effect with unsupported automation, and no v2 instance or plain effect', () => {
    expect(unsupportedEffectAutomation({ id: 'a', name: 'A', kind: 'buff', modifiers: [{ stat: 'evasion', value: 1 }] })).toBe(true);
    expect(unsupportedEffectAutomation({ id: 'a', name: 'A', kind: 'buff', rollOptions: [{ id: 'o', label: 'O' }] })).toBe(true);
    expect(unsupportedEffectAutomation({ id: 'a', name: 'A', kind: 'buff', actions: [{ id: 'x', label: 'X' }] })).toBe(true);
    expect(unsupportedEffectAutomation({ id: 'a', name: 'A', kind: 'buff', modifiers: [] })).toBe(false);
    expect(unsupportedEffectAutomation({ id: 'a', name: 'Prone', kind: 'debuff', until: 'manual', text: 'Lying down' })).toBe(false);
    expect(unsupportedEffectAutomation(instance('vigorHpSlots'))).toBe(false);
  });
});
