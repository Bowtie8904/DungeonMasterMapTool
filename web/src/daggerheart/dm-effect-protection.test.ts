import { describe, expect, it } from 'vitest';
import { storedV1EffectAutomation } from '../automation-v2/catalog';
import { convertV1EffectInstance } from '../automation-v2/convert-v1';
import { syncAutomationState } from './automation-state';
import { emptyCharacter } from './data';
import { applyRest, syncDerived } from './engine';
import { availableMitigations, computeDamage } from './damage';

// The v1 cases (addEffect replacement, v1 endEffect actions, v1 roll options and v1 negative-dice modifiers on a managed effect)
// were retired with the v1 engine (task M2). Managed effects with modifiers or mitigation are stored as their converted v2 instances.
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
    character.effects.push(convertV1EffectInstance({ id: 'dm-1', name: 'Ward', kind: 'buff', dmManaged: true,
      mitigation: [{ id: 'part-0', label: 'Ward', passive: true, halve: true, when: { type: 'magic' } }] }) as never);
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
    character.effects.push(convertV1EffectInstance({ id: 'dm-1', name: 'Vigor', kind: 'buff', until: 'rest', dmManaged: true,
      modifiers: [{ stat: 'hpSlots', value: 2 }, { stat: 'stressSlots', value: -3 }] }) as never);
    expect(syncAutomationState(character)).toBeUndefined();
    syncDerived(character);
    syncDerived(character);
    expect([character.hp.slots, character.stress.slots, character.stress.on]).toEqual([8, 3, 2]);
    applyRest(character, 'short');
    expect([character.hp.slots, character.hp.on, character.stress.slots, character.capacityApplied]).toEqual([6, 6, 6, undefined]);
  });

  // Task M5: the host's DmCustomEffects.reconcileCapacity agrees (storedV1EffectModifiersDoNotChangeCapacity).
  it('does not fold a stored v1 effect\'s hpSlots/stressSlots modifiers into capacity', () => {
    const character = emptyCharacter('Hero');
    character.hp = { total: 12, slots: 6, on: 6 };
    character.stress = { total: 12, slots: 6, on: 2 };
    character.effects.push({ id: 'dm-1', name: 'Vigor', kind: 'buff', until: 'rest', dmManaged: true,
      modifiers: [{ stat: 'hpSlots', value: 2 }, { stat: 'stressSlots', value: -3 }] } as never);
    syncDerived(character);
    expect([character.hp.slots, character.stress.slots, character.capacityApplied]).toEqual([6, 6, undefined]);
  });

  // Task M5: the effects page shows the v1 notice for any stored v1 effect automation, not only `actions`.
  it('recognizes every stored v1 effect automation, and no v2 instance or plain effect', () => {
    expect(storedV1EffectAutomation({ id: 'a', name: 'A', kind: 'buff', modifiers: [{ stat: 'evasion', value: 1 }] })).toBe(true);
    expect(storedV1EffectAutomation({ id: 'a', name: 'A', kind: 'buff', rollOptions: [{ id: 'o', label: 'O' }] })).toBe(true);
    expect(storedV1EffectAutomation({ id: 'a', name: 'A', kind: 'buff', actions: [{ id: 'x', label: 'X' }] })).toBe(true);
    expect(storedV1EffectAutomation({ id: 'a', name: 'A', kind: 'buff', modifiers: [] })).toBe(false);
    expect(storedV1EffectAutomation({ id: 'a', name: 'Prone', kind: 'debuff', until: 'manual', text: 'Lying down' })).toBe(false);
    expect(storedV1EffectAutomation(convertV1EffectInstance({ id: 'dm-1', name: 'Vigor', kind: 'buff', dmManaged: true,
      modifiers: [{ stat: 'hpSlots', value: 2 }] }))).toBe(false);
  });
});
