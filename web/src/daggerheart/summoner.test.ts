// Creating a character of a class with summoning circles: "Test Summoning Class" declares a resource (and a pool) per circle, grouped
// in the header; its subclass "Bound Path" binds an entity to a circle and names the spellcast trait.
import { describe, expect, it } from 'vitest';
import { testEntry, testRulesData } from '../test-support/test-catalogs';
import type { CompendiumEntry } from './compendium';
import { buildCharacter, emptyChoices, startingCards, subclassesOf } from './rules';

const data = testRulesData();
const CLASS = testEntry<CompendiumEntry>('classes', 'test-summoning-class');
const SUBCLASS = testEntry<CompendiumEntry>('classes', 'test-summoning-class-bound-path-foundation');
type ResourceStep = { type: string; id: string; initial: number };
const circles = (CLASS.features!.flatMap(feature => (feature.automation as { rules?: Array<{ steps: ResourceStep[] }> } | undefined)?.rules ?? [])
  .flatMap(rule => rule.steps).filter(step => step.type === 'resource'));

describe('summoning circles', () => {
  it('creates the class with its domains, the subclass spellcast trait and every circle at its initial value', () => {
    expect(subclassesOf(data, CLASS.name)).toEqual([SUBCLASS.name]);
    // An ancestry without creation grants, so the class's starting values show unchanged.
    const ch = { ...emptyChoices(), name: 'Summoner', className: CLASS.name, subclass: SUBCLASS.name,
      ancestry: testEntry('ancestries', 'test-other-ancestry').name, community: data.communities[0].name,
      primary: 'Test Blade', armor: 'Test Armor', experiences: ['Occult scholar', 'Spirit keeper'] };
    ch.cards = startingCards(data, ch).slice(0, 2).map(card => card.name);
    const c = buildCharacter(data, ch);
    expect(c.hp.slots).toBe(CLASS.startingHp);
    expect(c.evasion).toBe(CLASS.startingEvasion);
    expect(c.domains).toEqual(CLASS.domains);
    expect(c.traits.find(t => t.spellcast)?.name).toBe(SUBCLASS.spellcastTrait);
    expect(circles.length).toBeGreaterThan(1);
    for (const circle of circles) expect(c.resources?.[circle.id], circle.id).toBe(circle.initial);
  });
});
