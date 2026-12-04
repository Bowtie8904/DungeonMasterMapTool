import { describe, expect, it } from 'vitest';
import { emptyCharacter } from './data';
import { asksSpellcastRoll, criticalBonus, damageExpression, evalValue, syncDerived } from './engine';
import { currentSession, startSession } from '../core/session';
import { updateCharacterAutomation } from './persist';
import type { CompendiumFile } from './compendium';

import type { Automation } from '../automation-v2/schema';

/** A catalog automation block told apart by its note. */
const block = (note: string): Automation => ({ rules: [], notes: [note] });

function warlock() {
  const c = emptyCharacter('Warlock');
  c.className = 'Warlock';
  c.hp.slots = 5;
  c.traits.find((t) => t.name === 'Presence')!.mod = 2;
  c.traits.find((t) => t.name === 'Presence')!.spellcast = true;
  c.features = [{
    source: 'Class feature - Warlock', name: 'Favor', text: '', automation: block('Favor'),
  }];
  syncDerived(c);
  return c;
}

describe('configurable character automation', () => {
  it('reads the GM Fear and domain card counts in values', () => {
    const c = emptyCharacter('Sorcerer');
    c.loadout = [{ name: 'A', domain: 'Sage' } as never];
    c.vault = [{ name: 'B', domain: 'Sage' } as never, { name: 'C', domain: 'Arcana' } as never];
    currentSession().setGmFear(5);
    expect(evalValue('@fear', c)).toBe(5);
    expect(evalValue('@cards_sage', c)).toBe(2);
    startSession();
  });
  it('builds fixed spell damage', () => {
    const none = { value: 0, dice: [], names: [], contributions: [] };
    expect(damageExpression('1d20+3', 3, none, undefined, true)).toBe('1d20+3');
    expect(damageExpression('d6+1', 3, none, { extraDice: 1, dropLowest: 0 })).toBe('4d6+1');
  });
  it('only asks for a Spellcast button when the text requests the roll', () => {
    expect(asksSpellcastRoll('Make a **Spellcast Roll** against a target')).toBe(true);
    expect(asksSpellcastRoll('You gain a bonus to Spellcast Rolls.')).toBe(false);
  });
  it('computes critical damage as the maximum of the kept damage dice', () => {
    expect(criticalBonus('2d8+3')).toBe(16);
    expect(criticalBonus('3d8kh2+1d6+2')).toBe(22);
    expect(criticalBonus('2d8-1d4')).toBe(16);
  });

  it('refreshes feature rules but leaves equipment and items untouched', () => {
    const c = warlock();
    c.features[0].automation = undefined;
    c.resources!.favor = 1;
    c.hp.slots = 9;
    c.inventory.push({ name: 'Charging Quiver', type: 'gear', qty: 1 });
    const files = [
      { category: 'classes', entries: [{ name: 'Warlock', kind: 'class', features: [{ name: 'Favor', text: '', automation: block('Favor') }] }] },
      { category: 'items', entries: [{ name: 'Charging Quiver', automation: block('Arrow') }] },
    ] as CompendiumFile[];
    updateCharacterAutomation(c, files);
    expect(c.resources!.favor).toBe(1);
    expect(c.hp.slots).toBe(9);
    expect(c.features[0].automation).toEqual(block('Favor'));
    expect(c.inventory.find(item => item.name === 'Charging Quiver')!.automation).toBeUndefined();
  });

  it('refreshes learned subclass features from the correct stage', () => {
    const c = warlock();
    c.subclass = 'Test';
    c.features.push({ source: 'Subclass mastery - Test', name: 'Improvement', text: '' });
    updateCharacterAutomation(c, [{
      category: 'classes', entries: [
        { name: 'Warlock: Test', parent: 'Warlock', kind: 'subclass', stage: 'foundation', features: [{ name: 'Improvement', text: '', automation: block('foundation') }] },
        { name: 'Warlock: Test', parent: 'Warlock', kind: 'subclass', stage: 'mastery', features: [{ name: 'Improvement', text: '', automation: block('mastery') }] },
      ],
    }] as CompendiumFile[]);
    expect(c.features[1].automation).toEqual(block('mastery'));
  });
});
