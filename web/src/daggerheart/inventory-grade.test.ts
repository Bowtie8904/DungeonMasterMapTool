import { afterEach, expect, it, vi } from 'vitest';
import { gradedItemName, rarityGrade, tierGrade } from './inventory-grade';
import { sharedText } from './text-catalog';

class Element {
  className = '';
  title = '';
  children: Array<Element | string> = [];
  classList = { add: (...names: string[]) => { this.className += ` ${names.join(' ')}`; } };
  constructor(readonly tag: string) {}
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  addEventListener(): void {}
}

afterEach(() => vi.unstubAllGlobals());

const tier = (n: number) => sharedText('inventory.grade.tier', { tier: n });

it.each([
  ['common', 1, sharedText('inventory.grade.rarity.common')],
  [' UNCOMMON ', 2, sharedText('inventory.grade.rarity.uncommon')],
  ['Rare', 3, sharedText('inventory.grade.rarity.rare')],
  ['Legendary', 4, sharedText('inventory.grade.rarity.legendary')],
] as const)('maps %s rarity to grade %i', (rarity, level, label) => {
  expect(rarityGrade(rarity)).toEqual({ level, label });
});

it('uses the Common color without labeling unclassified rarities as Common', () => {
  for (const value of ['Foraged', '', '  ', 'mythic', undefined, null, 3]) {
    expect(rarityGrade(value)).toEqual({ level: 1, label: sharedText('inventory.grade.rarity.unclassified') });
  }
});

it('does not invent equipment tiers', () => {
  for (const value of [0, -1, 2.5, 5, NaN]) expect(tierGrade(value)).toBeUndefined();
  expect([1, 2, 3, 4].map(tierGrade)).toEqual([
    { level: 1, label: tier(1) }, { level: 2, label: tier(2) },
    { level: 3, label: tier(3) }, { level: 4, label: tier(4) },
  ]);
});

it('keeps the name and accessible grade even without artwork', () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag) });
  const name = gradedItemName({ name: 'Old sword' }, tierGrade(3)) as unknown as Element;
  expect(name.className.split(' ')).toContain('inventory-grade-3');
  expect(name.title).toBe(tier(3));
  expect(name.children).toMatchObject([
    { className: 'item-name-text', children: ['Old sword'] },
    { className: 'inventory-grade-label', children: [` (${tier(3)})`] },
  ]);
  const unclassified = gradedItemName({ name: 'Unknown' }, rarityGrade(undefined)) as unknown as Element;
  expect(unclassified.className.split(' ')).toContain('inventory-grade-1');
  expect(unclassified.title).toBe(sharedText('inventory.grade.rarity.unclassified'));
  expect(unclassified.children).toMatchObject([
    { className: 'item-name-text', children: ['Unknown'] },
    { className: 'inventory-grade-label', children: [` (${sharedText('inventory.grade.rarity.unclassified')})`] },
  ]);
  expect(gradedItemName({ name: 'Unknown' }).className).toBe('item-name');
});
