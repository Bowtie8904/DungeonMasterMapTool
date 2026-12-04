import { liveCatalogText } from '../test-support/catalog-fixtures';
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import {
  buildCharacter, emptyChoices, guideFor, startingCards, subclassesOf, suggestedTraits, type RulesData,
} from './rules';

const load = (name: string): CompendiumFile =>
  JSON.parse(liveCatalogText(name));
const catalog = load('classes');
const data: RulesData = {
  classes: catalog.entries, ancestries: load('ancestries').entries, communities: load('communities').entries,
  weapons: load('weapons').entries, armor: load('armor').entries, consumables: load('consumables').entries,
  cards: load('domain-cards').entries, transformations: load('transformations').entries, items: load('items').entries,
};

// The v1 Summoner actions, circles, triggers, roll options and mitigations were retired (task M2).
describe('Summoner playtest catalog', () => {
  it.each(['Necromancy', 'Theurgy'])('creates %s with both domains, Knowledge and catalog-backed keepsakes', subclass => {
    const guide = guideFor('Summoner');
    const ch = { ...emptyChoices(), name: 'Summoner', className: 'Summoner',
      subclass: subclassesOf(data, 'Summoner').find(s => s.endsWith(subclass))!,
      ancestry: 'Human', community: data.communities[0].name, traits: suggestedTraits(guide),
      primary: guide.primary, armor: guide.armor, classItem: guide.classItems[0],
      experiences: ['Occult scholar', 'Spirit keeper'] };
    ch.cards = startingCards(data, ch).slice(0, 2).map(card => card.name);
    const c = buildCharacter(data, ch);
    expect(c.hp.slots).toBe(6);
    expect(c.evasion).toBe(10);
    expect(c.domains).toEqual(['Blood', 'Splendor']);
    expect(c.traits.find(t => t.spellcast)?.name).toBe('Knowledge');
    expect(c.activeWeapons[0].name).toBe('Greatstaff');
    expect(c.activeArmor?.name).toBe('Leather Armor');
    expect(c.inventory.some(i => i.name === guide.classItems[0])).toBe(true);
    expect(c.resources?.['summoner-circle-1']).toBe(0);
    for (const name of guide.classItems) {
      const item = data.items!.find(i => i.name === name)!;
      expect(item).toBeDefined();
      expect(readFileSync(new URL(`../../public${item.image}`, import.meta.url), 'utf8')).toContain('<svg');
    }
    expect(catalog.entries.filter(e => e.parent === 'Summoner' && e.name.endsWith(subclass))
      .map(e => e.stage).sort()).toEqual(['foundation', 'mastery', 'specialization']);
  });
});
