import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { createVariant, variantNameProblem, type CatalogObject } from './catalog-fields';
import { mockCharacter } from './daggerheart/data';
import { addEffect, type EffectDef } from './daggerheart/engine';
import { v1CatalogText } from './catalog-fixtures';

describe('compendium copies', () => {
  it('creates renamed variants whose buffs stack with the base item', () => {
    const potion = (JSON.parse(readFileSync(new URL('../../dmmap-daggerheart/consumables.json', import.meta.url), 'utf8')) as { entries: CatalogObject[] })
      .entries;
    const base = potion.find(entry => entry.name === 'Bolster Potion')!;
    const variant = createVariant(base, ' Red Lemonade ', potion);
    expect(variant).toMatchObject({ id: 'red-lemonade', name: 'Red Lemonade', variantOf: base.id, text: base.text });
    expect(variantNameProblem(potion, 'bolster potion')).toMatch(/already exists/);
    expect(variantNameProblem(potion, 'Red Lemonade')).toBe('');
    expect(createVariant(base, 'Red Lemonade', [...potion, variant]).id).toBe('red-lemonade-2');
    expect(base.name).toBe('Bolster Potion');
    // Since R3 the maintained potion is a v2 source: its effect is applied by an `applyEffect` step, keyed by its name.
    const effectOf = (entry: CatalogObject) => (((entry.automation as CatalogObject).rules as CatalogObject[])[0].steps as CatalogObject[])
      .find(step => step.type === 'applyEffect')!.effect as CatalogObject;
    const baseEffect = effectOf(base);
    const variantEffect = effectOf(variant);
    expect(variantEffect.name).toBe('Next Strength Roll +1 (Red Lemonade)');
    expect(baseEffect.name).toBe('Next Strength Roll +1');
    // The key and the step that removes the effect follow the rename, so the two buffs stack instead of replacing each other.
    expect(variantEffect.key).toBe('Next Strength Roll +1 (Red Lemonade)');
    expect(JSON.stringify(variantEffect.automation)).toContain('"key":"Next Strength Roll +1 (Red Lemonade)"');
    expect(JSON.stringify(variantEffect.automation)).not.toContain('"key":"Next Strength Roll +1"');
    expect(baseEffect.key).toBe('Next Strength Roll +1');

    // The v1 original (still used by external catalogs) renames the same way and its effects stack on the v1 engine.
    const v1Potion = (JSON.parse(v1CatalogText('consumables')) as { entries: CatalogObject[] }).entries.find(entry => entry.name === 'Bolster Potion')!;
    const v1Variant = createVariant(v1Potion, 'Red Lemonade', potion);
    const c = mockCharacter();
    c.effects = [];
    for (const entry of [v1Potion, v1Variant]) {
      const effect = ((((entry.automation as CatalogObject).actions as CatalogObject[])[0].steps as CatalogObject[])[0].effect) as unknown as EffectDef;
      addEffect(c, effect, String(entry.name));
    }
    expect(c.effects.map(e => e.name)).toEqual(['Next Strength Roll +1', 'Next Strength Roll +1 (Red Lemonade)']);
  });
});
