import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { createVariant, type CatalogObject } from './catalog-fields';
import { readPath, replaceFormula, variantAutomationProblem, variantFields, writeField } from './variant-fields';

const load = (category: string, id: string): CatalogObject => {
  const file = JSON.parse(readFileSync(new URL(`../../dmmap-daggerheart/${category}.json`, import.meta.url), 'utf8')) as { entries: CatalogObject[] };
  return file.entries.find(entry => entry.id === id)!;
};

describe('flat variant fields of v2 automation (R3 review)', () => {
  const honed = () => {
    const subclass = load('classes', 'wizard-school-of-knowledge-mastery') as unknown as { features: Array<{ name: string; automation: CatalogObject }> };
    const feature = subclass.features.find(item => item.name === 'Honed Expertise')!;
    return { id: 'honed', name: 'Honed Expertise', text: 'Roll a d6; on 5+ refund.', automation: structuredClone(feature.automation) } as CatalogObject;
  };

  it('edits a paired dice object and its diceText together, and hides the derived text', () => {
    const entry = honed();
    expect(variantAutomationProblem('classes', entry)).toBe('');
    const fields = variantFields(entry);
    expect(fields.some(field => field.path[field.path.length - 1] === 'diceText')).toBe(false);
    const dice = fields.find(field => field.kind === 'dice')!;
    expect(dice.value).toBe('1d6');
    expect(writeField(entry, dice, '2d8+1')).toBe(true);
    const step = readPath(entry, dice.path.slice(0, -1)) as CatalogObject;
    expect(step).toMatchObject({ dice: { count: 2, sides: 8, bonus: 1 }, diceText: '2d8+1' });
    expect(variantAutomationProblem('classes', entry)).toBe('');
  });

  it('refuses dice outside the v2 bounds and reports an invalid copy instead of saving it', () => {
    const entry = honed();
    const dice = variantFields(entry).find(field => field.kind === 'dice')!;
    expect(writeField(entry, dice, '1d1')).toBe(false);
    expect(writeField(entry, dice, '1d1001')).toBe(false);
    expect(readPath(entry, dice.path)).toEqual({ count: 1, sides: 6 });
    // A copy whose v2 block no longer validates (here a hand-broken label) is refused with the field and reason.
    (readPath(entry, dice.path.slice(0, -1)) as CatalogObject).diceText = '1d4';
    expect(variantAutomationProblem('classes', entry)).toMatch(/cannot be saved: .*diceText: Experience refund dice and label/);
  });
});

describe('flat variant fields', () => {
  it('exposes a healing potion dice formula and description, but no plumbing', () => {
    const potion = structuredClone(load('consumables', 'minor-health-potion'));
    const fields = variantFields(potion);
    const dice = fields.find(field => field.kind === 'dice')!;
    expect(dice.value).toBe('1d4');
    expect(fields.some(field => field.label === 'Description')).toBe(true);
    expect(fields.every(field => !/\b(id|op|name)\b/i.test(field.label))).toBe(true);
    expect(writeField(potion, dice, '2d6+1')).toBe(true);
    expect(writeField(potion, dice, 'banana')).toBe(false);
    // Since R3 the maintained potion is v2: its dice are a `{count, sides, bonus?}` object, edited as one formula.
    expect(readPath(potion, dice.path)).toEqual({ count: 2, sides: 6, bonus: 1 });
    expect(writeField(potion, dice, 'd8')).toBe(true);
    expect(readPath(potion, dice.path)).toEqual({ count: 1, sides: 8 });
    const v1 = { name: 'Old', automation: { actions: [{ id: 'use', label: 'Drink', steps: [{ heal: { dice: '1d4' } }] }] } } as unknown as CatalogObject;
    const v1Dice = variantFields(v1).find(field => field.kind === 'dice')!;
    expect(writeField(v1, v1Dice, '2d6+1')).toBe(true);
    expect(readPath(v1, v1Dice.path)).toBe('2d6+1');
    expect(replaceFormula('Clear 1d4 HP.', '1d4', '2d6+1')).toBe('Clear 2d6+1 HP.');
    expect(replaceFormula('Clear 11d4 HP.', '1d4', '2d6')).toBe('Clear 11d4 HP.');
  });

  it('exposes weapon statistics and feature text, and armor numbers', () => {
    const bow = structuredClone(load('weapons', 'longbow'));
    const labels = variantFields(bow).map(field => field.label);
    expect(labels).toEqual(expect.arrayContaining(['Feature text', 'Damage dice', 'Damage bonus', 'Range', 'Trait']));
    const feature = variantFields(bow).find(field => field.label === 'Feature text')!;
    writeField(bow, feature, 'Custom text');
    expect((bow.feature as CatalogObject).text).toBe('Custom text');
    const bonus = variantFields(bow).find(field => field.label === 'Damage bonus')!;
    expect(writeField(bow, bonus, '5')).toBe(true);
    expect(((bow.weapon as CatalogObject).damage as CatalogObject).bonus).toBe(5);
    const plate = structuredClone(load('armor', 'full-plate-armor'));
    const armor = variantFields(plate);
    expect(armor.map(field => field.label)).toEqual(expect.arrayContaining(['Armor score', 'Major threshold', 'Severe threshold', 'Evasion: Bonus']));
    expect(armor.find(field => field.label === 'Evasion: Bonus')).toBeDefined();
  });

  it('keeps edited values after the unique-name copy is made', () => {
    const potion = structuredClone(load('consumables', 'bolster-potion'));
    const fields = variantFields(potion);
    const bonus = fields.find(field => field.label.endsWith('Bonus'))!;
    writeField(potion, bonus, '3');
    const copy = createVariant(potion, 'Red Lemonade', []);
    expect(copy.name).toBe('Red Lemonade');
    expect(JSON.stringify(copy)).toContain('(Red Lemonade)');
    expect(JSON.stringify(copy)).toContain('"value":3');
  });
});
