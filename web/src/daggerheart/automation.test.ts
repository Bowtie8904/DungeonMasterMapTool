import { describe, expect, it } from 'vitest';
import { emptyCharacter } from './data';
import { asksSpellcastRoll, criticalBonus, damageExpression, evalValue, setGmFear, syncDerived } from './engine';
import { updateCharacterAutomation } from './persist';
import type { CompendiumFile } from './compendium';
import type { Automation } from '../automation-v2/v1-types';

function warlock() {
  const c = emptyCharacter('Warlock');
  c.className = 'Warlock';
  c.hp.slots = 5;
  c.traits.find((t) => t.name === 'Presence')!.mod = 2;
  c.traits.find((t) => t.name === 'Presence')!.spellcast = true;
  c.features = [{
    source: 'Class feature - Warlock', name: 'Favor', text: '',
    automation: {
      resources: [{ id: 'favor', label: 'Favor', initial: 3 }],
      actions: [{ id: 'tribute', label: 'Tribute', timing: 'downtime', steps: [{ op: 'gain', resource: 'favor', amount: '@spellcast' }] }],
      rollOptions: [{ id: 'patron', label: 'Patron Die', roll: 'action', dice: 'd6', diceByLevel: { '5': 'd8' }, cost: { favor: 1 } }],
    },
  }];
  syncDerived(c);
  return c;
}

describe('configurable character automation', () => {
  // v1 roll options/triggers, actions, uses and custom resources retired (task M2).
  it('reads the GM Fear and domain card counts in values', () => {
    const c = emptyCharacter('Sorcerer');
    c.loadout = [{ name: 'A', domain: 'Sage' } as never];
    c.vault = [{ name: 'B', domain: 'Sage' } as never, { name: 'C', domain: 'Arcana' } as never];
    setGmFear(5);
    expect(evalValue('@fear', c)).toBe(5);
    expect(evalValue('@cards_sage', c)).toBe(2);
    setGmFear(0);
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
      { category: 'classes', entries: [{ name: 'Warlock', kind: 'class', features: [{ name: 'Favor', text: '', automation: { resources: [{ id: 'favor', label: 'Favor', initial: 3 }] } }] }] },
      { category: 'items', entries: [{ name: 'Charging Quiver', automation: { rollOptions: [{ id: 'arrow', label: 'Arrow', roll: 'damage', value: '@tier' }] } }] },
    ] as CompendiumFile[];
    updateCharacterAutomation(c, files);
    expect(c.resources!.favor).toBe(1);
    expect(c.hp.slots).toBe(9);
    expect((c.features[0] as { automation?: Automation }).automation?.resources).toHaveLength(1);
    expect(c.inventory.find(item => item.name === 'Charging Quiver')!.automation).toBeUndefined();
  });

  it('refreshes learned subclass features from the correct stage', () => {
    const c = warlock();
    c.subclass = 'Test';
    c.features.push({ source: 'Subclass mastery - Test', name: 'Improvement', text: '' });
    updateCharacterAutomation(c, [{
      category: 'classes', entries: [
        { name: 'Warlock: Test', parent: 'Warlock', kind: 'subclass', stage: 'foundation', features: [{ name: 'Improvement', text: '', automation: { modifiers: [{ stat: 'evasion', value: 1 }] } }] },
        { name: 'Warlock: Test', parent: 'Warlock', kind: 'subclass', stage: 'mastery', features: [{ name: 'Improvement', text: '', automation: { modifiers: [{ stat: 'evasion', value: 3 }] } }] },
      ],
    }] as CompendiumFile[]);
    expect(c.features[1].automation?.modifiers).toEqual([{ stat: 'evasion', value: 3 }]);
  });
});
