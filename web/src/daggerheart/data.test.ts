import { describe, expect, it } from 'vitest';
import { dualityExpression, dualityResult, dualitySucceeds, handsUsed, mockCharacter, tierOf } from './data';
import {
  applyRest, damageContributions, damageExpression, derivedStats, rollBonus, syncDerived, traitContributions, traitTotal,
} from './engine';
import { addToSheet } from './compendium';
import { convertV1Automation, convertV1EffectInstance } from '../automation-v2/convert-v1';
import { syncAutomationState } from './automation-state';

// v1 modifiers are no longer read (task M2): sources carry the converted v2 form of the v1 data.
const v2Of = (v1: unknown, category: 'armor' | 'weapons' = 'armor') => convertV1Automation(structuredClone(v1), category, '/automation');

describe('daggerheart data', () => {
  it('maps level to tier', () => {
    expect([1, 2, 4, 5, 7, 8, 10].map(tierOf)).toEqual([1, 2, 2, 3, 3, 4, 4]);
  });

  it('derives stats from armor and level', () => {
    const c = mockCharacter();
    c.activeArmor!.automation = v2Of({ modifiers: [{ stat: 'evasion', value: 1 }] });
    expect(syncAutomationState(c)).toBeUndefined();
    expect(derivedStats(c)).toMatchObject({ major: 8, severe: 14, evasion: 13, armorSlots: 3 });
    c.activeArmor = undefined;
    expect(derivedStats(c)).toMatchObject({ major: 3, severe: 6, evasion: 12 });
  });

  it('applies armor penalties and syncs armor slots', () => {
    const c = mockCharacter();
    c.activeArmor = {
      name: 'Full Plate', score: 4, major: 11, severe: 25, tier: 3,
      automation: v2Of({ modifiers: [{ stat: 'evasion', value: -2 }, { stat: 'trait.Agility', value: -1 }] }),
    };
    expect(syncAutomationState(c)).toBeUndefined();
    const base = traitTotal({ ...c, activeArmor: undefined }, 'Agility');
    expect(derivedStats(c).evasion).toBe(10);
    expect(traitTotal(c, 'Agility')).toBe(base - 1);
    syncDerived(c);
    expect(c.armorTrack.slots).toBe(4);
  });

  // The v1 control and health potion actions (runAction, consumable roll bonuses) were retired with the v1 engine (task M2).
  it('rests expire effects', () => {
    const c = mockCharacter();
    c.effects.push(convertV1EffectInstance({ id: 'rested', name: 'Rested', kind: 'buff', until: 'rest' }) as never);
    applyRest(c, 'short');
    expect(c.effects).toHaveLength(0);
  });

  it('names trait penalties, weapon features and every roll modifier separately', () => {
    const c = mockCharacter();
    c.activeArmor!.automation = v2Of({ modifiers: [{ stat: 'trait.Agility', value: -1 }] });
    c.activeWeapons[0].feature = { name: 'Accurate', text: '' };
    // Task TX3a: the weapon's passive modifier is labelled "<weapon> - <feature>", as its breakdown line showed it.
    const weapon = c.activeWeapons[0].name;
    c.activeWeapons[0].automation = convertV1Automation({ modifiers: [{ roll: 'attack', value: 1 }] }, 'weapons', '/automation', new Map(), weapon,
      weapon, { source: weapon, passive: `${weapon} - Accurate` });
    c.effects.push(convertV1EffectInstance({ id: 'blessing', name: 'Blessing', kind: 'buff', modifiers: [{ roll: 'attack', value: 2, dice: 'd4' }] }) as never);
    expect(syncAutomationState(c)).toBeUndefined();
    const bonus = rollBonus(c, ['attack', 'trait:Agility'], c.activeWeapons[0]);
    expect(bonus.contributions).toEqual([
      { label: 'Blessing', expression: '2+1d4', rollSource: { name: 'Blessing', text: '', source: 'Active effect' } },
      { label: 'Shortbow - Accurate', expression: '1', rollSource: {
        name: 'Shortbow', text: 'Accurate\n\n', source: 'Agility - Far - 2d6+3 phys',
      } },
    ]);
    expect(rollBonus(c, ['attack', 'trait:Agility']).contributions).toEqual([{ label: 'Blessing', expression: '2+1d4',
      rollSource: { name: 'Blessing', text: '', source: 'Active effect' } }]);
    const trait = traitContributions(c, 'Agility');
    expect(trait.map(s => Number(s.expression))).toEqual([2, -1]);
    expect(trait.reduce((n, s) => n + Number(s.expression), 0)).toBe(traitTotal(c, 'Agility'));
    const damage = damageContributions(c, c.activeWeapons[0], rollBonus(c, ['damage']));
    expect(damage[0]).toMatchObject({ label: 'Shortbow damage (Proficiency 2)', expression: '2d6', notes: [{ label: 'Base Proficiency', impact: '2 dice' }] });
    expect(damage[1]).toMatchObject({ label: 'Shortbow damage bonus', expression: '+3' });
    expect(damage[0].rollSource).toEqual(damage[1].rollSource);
    c.effects.push(convertV1EffectInstance({ id: 'potion', name: 'Proficiency Potion', kind: 'buff', modifiers: [{ stat: 'proficiency', value: 1 }] }) as never);
    expect(syncAutomationState(c)).toBeUndefined();
    const boosted = damageContributions(c, c.activeWeapons[0], rollBonus(c, ['damage']));
    expect(boosted[0].expression).toBe('3d6');
    expect(boosted[0].notes).toContainEqual({ label: 'Proficiency Potion', impact: '+1 die' });
  });

  it('adds compendium entries to the sheet', () => {
    const c = mockCharacter();
    const before = c.carriedArmor.length;
    expect(addToSheet(c, 'armor', { name: 'Test Mail', tier: 1, armor: { score: 3, major: 6, severe: 12 } } as never)).not.toBeNull();
    expect(c.carriedArmor).toHaveLength(before + 1);
    expect(damageExpression('d8', 2, { value: 1, dice: [], applied: [], names: [] } as never)).toContain('2d8');
  });

  it('counts hands of active weapons', () => {
    expect(handsUsed(mockCharacter())).toBe(2);
  });

  it('builds duality expressions', () => {
    expect(dualityExpression(0, 0)).toBe('2d12');
    expect(dualityExpression(3, 1)).toBe('2d12+1d6+3');
    expect(dualityExpression(-1, -1)).toBe('2d12-1d6-1');
    expect(dualityExpression(2, 1, 12, 12, 8)).toBe('2d12+1d8+2');
    expect(dualityExpression(2, -1, 12, 12, 8)).toBe('2d12-1d6+2');
  });

  it('interprets duality rolls', () => {
    const r = dualityResult([9, 4, -3], 12 + 2);
    expect(r).toMatchObject({ outcome: 'hope', advantage: -3, mod: 4, total: 14 });
    expect(dualitySucceeds(r, 15)).toBe(false);
    const crit = dualityResult([5, 5], 10);
    expect(crit.outcome).toBe('crit');
    expect(dualitySucceeds(crit, 99)).toBe(true);
  });
});
