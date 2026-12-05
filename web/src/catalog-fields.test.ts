import { describe, expect, it } from 'vitest';
import { createVariant, variantNameProblem, type CatalogObject } from './catalog-fields';
import { testCatalog } from './test-support/test-catalogs';

describe('compendium copies', () => {
  it('creates renamed variants whose buffs stack with the base item', () => {
    const consumables = testCatalog<{ entries: CatalogObject[] }>('consumables').entries;
    // A consumable whose action applies an effect keyed by its name, which a step of the effect removes again by that key.
    const base = consumables.find(entry => entry.id === 'test-buff-draught')!;
    const baseName = base.name as string;
    const variant = createVariant(base, ' Red Lemonade ', consumables);
    expect(variant).toMatchObject({ id: 'red-lemonade', name: 'Red Lemonade', variantOf: base.id, text: base.text });
    expect(variantNameProblem(consumables, baseName.toLowerCase())).toMatch(/already exists/);
    expect(variantNameProblem(consumables, 'Red Lemonade')).toBe('');
    expect(createVariant(base, 'Red Lemonade', [...consumables, variant]).id).toBe('red-lemonade-2');
    expect(base.name).toBe(baseName);
    const effectOf = (entry: CatalogObject) => (((entry.automation as CatalogObject).rules as CatalogObject[])[0].steps as CatalogObject[])
      .find(step => step.type === 'applyEffect')!.effect as CatalogObject;
    const baseEffect = effectOf(base);
    const baseKey = baseEffect.key as string;
    const variantEffect = effectOf(variant);
    expect(variantEffect.name).toBe(`${baseEffect.name as string} (Red Lemonade)`);
    expect(baseEffect.name).toBe(baseKey);
    // The key and the step that removes the effect follow the rename, so the two buffs stack instead of replacing each other.
    expect(variantEffect.key).toBe(`${baseKey} (Red Lemonade)`);
    expect(JSON.stringify(variantEffect.automation)).toContain(`"key":"${baseKey} (Red Lemonade)"`);
    expect(JSON.stringify(variantEffect.automation)).not.toContain(`"key":"${baseKey}"`);
    expect(baseEffect.key).toBe(baseKey);
  });
});
