import { describe, expect, it } from 'vitest';
import { dualityExpression, dualityResult, dualitySucceeds, handsUsed, mockCharacter, tierOf } from './data';
import {
  applyRest, damageContributions, damageExpression, derivedStats, rollBonus, syncDerived, traitContributions, traitTotal,
} from './engine';
import { addToSheet } from './compendium';
import { syncAutomationState } from './automation-state';
import type { Automation } from '../automation/schema';
import FIXTURES from '../test-support/fixtures/daggerheart/data.json';
import { sharedPlural, sharedText } from './text-catalog';

// The sources and effects carry passive modifier rules frozen in test-support/fixtures/daggerheart/data.json.
const fixture = (name: keyof typeof FIXTURES): Automation => structuredClone(FIXTURES[name]) as unknown as Automation;
const effect = (name: keyof typeof FIXTURES) => structuredClone(FIXTURES[name]) as never;

describe('daggerheart data', () => {
  it('maps level to tier', () => {
    expect([1, 2, 4, 5, 7, 8, 10].map(tierOf)).toEqual([1, 2, 2, 3, 3, 4, 4]);
  });

  it('derives stats from armor and level', () => {
    const c = mockCharacter();
    c.activeArmor!.automation = fixture('armor evasion +1');
    expect(syncAutomationState(c)).toBeUndefined();
    expect(derivedStats(c)).toMatchObject({ major: 8, severe: 14, evasion: 13, armorSlots: 3 });
    c.activeArmor = undefined;
    expect(derivedStats(c)).toMatchObject({ major: 3, severe: 6, evasion: 12 });
  });

  it('applies armor penalties and syncs armor slots', () => {
    const c = mockCharacter();
    c.activeArmor = {
      name: 'Test Heavy Plate', score: 4, major: 11, severe: 25, tier: 3,
      automation: fixture('Test Heavy Plate'),
    };
    expect(syncAutomationState(c)).toBeUndefined();
    const base = traitTotal({ ...c, activeArmor: undefined }, 'Agility');
    expect(derivedStats(c).evasion).toBe(10);
    expect(traitTotal(c, 'Agility')).toBe(base - 1);
    syncDerived(c);
    expect(c.armorTrack.slots).toBe(4);
  });

  it('rests expire effects', () => {
    const c = mockCharacter();
    c.effects.push(effect('Rested effect'));
    applyRest(c, 'short');
    expect(c.effects).toHaveLength(0);
  });

  it('names trait penalties, weapon features and every roll modifier separately', () => {
    const c = mockCharacter();
    c.activeArmor!.automation = fixture('armor Agility -1');
    c.activeWeapons[0].name = 'Test Bow';
    c.activeWeapons[0].feature = { name: 'Accurate', text: '' };
    // The weapon's passive modifier is labelled "<weapon> - <feature>".
    c.activeWeapons[0].automation = fixture('Test Bow - Accurate');
    c.effects.push(effect('Blessing effect'));
    expect(syncAutomationState(c)).toBeUndefined();
    const bonus = rollBonus(c, ['attack', 'trait:Agility'], c.activeWeapons[0]);
    expect(bonus.contributions).toEqual([
      { label: 'Blessing', expression: '2+1d4', rollSource: { name: 'Blessing', text: '', source: 'Active effect' } },
      { label: 'Test Bow - Accurate', expression: '1', rollSource: {
        name: 'Test Bow', text: 'Accurate\n\n', source: 'Agility - Far - 2d6+3 phys',
      } },
    ]);
    expect(rollBonus(c, ['attack', 'trait:Agility']).contributions).toEqual([{ label: 'Blessing', expression: '2+1d4',
      rollSource: { name: 'Blessing', text: '', source: 'Active effect' } }]);
    const trait = traitContributions(c, 'Agility');
    expect(trait.map(s => Number(s.expression))).toEqual([2, -1]);
    // The trait modifier row names its source on hover, like the roll bonus rows above.
    expect(trait[0].rollSource).toBeUndefined();
    expect(trait[1]).toMatchObject({ label: c.activeArmor!.name, rollSource: { name: c.activeArmor!.name } });
    expect(trait.reduce((n, s) => n + Number(s.expression), 0)).toBe(traitTotal(c, 'Agility'));
    const damage = damageContributions(c, c.activeWeapons[0], rollBonus(c, ['damage']));
    expect(damage[0]).toMatchObject({ label: sharedText('damage.breakdown.proficiency', { label: sharedText('damage.rollLabel', { label: 'Test Bow' }), proficiency: 2 }),
      expression: '2d6', notes: [{ label: sharedText('damage.breakdown.baseProficiency'), impact: sharedPlural('damage.breakdown.dice', 2, { count: 2 }) }] });
    expect(damage[1]).toMatchObject({ label: sharedText('damage.breakdown.bonus', { label: sharedText('damage.rollLabel', { label: 'Test Bow' }) }), expression: '+3' });
    expect(damage[0].rollSource).toEqual(damage[1].rollSource);
    c.effects.push(effect('Test Proficiency Draught effect'));
    expect(syncAutomationState(c)).toBeUndefined();
    const boosted = damageContributions(c, c.activeWeapons[0], rollBonus(c, ['damage']));
    expect(boosted[0].expression).toBe('3d6');
    expect(boosted[0].notes).toContainEqual({ label: 'Test Proficiency Draught', impact: sharedPlural('damage.breakdown.dice', 1, { count: '+1' }) });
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
