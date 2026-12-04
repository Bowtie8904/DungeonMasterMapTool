// Martial stances, the Combo die and a generated weapon (the Brawler's): the test class "Test Stance Class" has a generated unarmed
// weapon and a Combo option, its subclass "Test Stance Class: Stance Path" declares the stances.
import { describe, expect, it } from 'vitest';
import { testCatalog, testRulesData } from '../test-support/test-catalogs';
import { emptyCharacter } from './data';
import type { CompendiumFile } from './compendium';
import { syncDerived } from './engine';
import { comboDie, martialStances, missingStanceChoices, stanceProblems } from './brawler';
import { advancementLeft, applyLevelUp, buildCharacter, creationProblems, creationUnarmedWeapon, emptyChoices, levelUpCards, levelUpProblems } from './rules';

const catalog: CompendiumFile = testCatalog('classes');
const CLASS = 'Test Stance Class';
const SUBCLASS = 'Test Stance Class: Stance Path';

function fighter(level = 10) {
  const c = emptyCharacter('Fighter');
  c.className = CLASS;
  c.subclass = 'Stance Path';
  c.level = level;
  c.hp.slots = 6;
  c.evasion = 10;
  c.hope.on = 6;
  c.proficiency.on = 3;
  c.traits.find(t => t.name === 'Instinct')!.mod = 3;
  c.features = catalog.entries.filter(e => e.id === 'test-stance-class' || e.id.startsWith('test-stance-class-stance-path-'))
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), source: e.kind === 'class' ? `Class feature - ${CLASS}` : `Subclass ${e.stage} - Stance Path` })));
  c.knownStances = martialStances(c).map(s => s.name);
  syncDerived(c);
  return c;
}

describe('martial stances and the Combo die', () => {
  it('limits legacy stance catch-up to levels after acquiring the foundation', () => {
    const c = fighter(7);
    c.knownStances = [];
    expect(missingStanceChoices(c)).toBe(8);
    // The multiclass foundation is recognized by the subclass name the code keys on (brawler.ts missingStanceChoices).
    c.levelUps = [{ level: 5, advancements: [{ type: 'multiclass', multiclass: {
      className: 'Brawler', domain: 'Bone', subclass: 'Brawler: Martial Artist',
    } }] }];
    expect(missingStanceChoices(c)).toBe(4);
    c.knownStances = martialStances(c).filter(s => s.tier === 1).slice(0, 2).map(s => s.name);
    expect(missingStanceChoices(c)).toBe(2);
  });

  it('scales the Combo die with Combo advancements a Combo source offers', () => {
    const c = fighter();
    expect(comboDie(c)).toBe(4);
    c.levelUps = [{ level: 2, advancements: [{ type: 'combo' }] }, { level: 5, advancements: [{ type: 'combo' }] }];
    expect(comboDie(c)).toBe(8);
    expect(advancementLeft(c, 'combo', 6)).toBe(0);
    expect(advancementLeft(c, 'combo', 8)).toBe(1);
    c.features = c.features.filter(f => !JSON.stringify(f.automation ?? {}).includes('"combo":true'));
    expect(advancementLeft(c, 'combo', 8)).toBe(0);
  });

  it('requires two tier-1 creation stances and one eligible new stance per level, with the generated weapon as the primary', () => {
    const data = testRulesData();
    const stances = martialStances(fighter());
    const tier1 = stances.filter(s => s.tier === 1).map(s => s.name);
    const tier2 = stances.filter(s => s.tier === 2).map(s => s.name);
    const tier4 = stances.filter(s => s.tier === 4).map(s => s.name);
    const choices = { ...emptyChoices(), className: CLASS, subclass: SUBCLASS, ancestry: 'Test Ancestry', community: 'Test Community',
      experiences: ['Fighter', 'Wanderer'], stances: tier1.slice(0, 2) };
    choices.primary = creationUnarmedWeapon(data, choices)!.name;
    choices.armor = 'Test Armor';
    choices.cards = data.cards.filter(card => card.level === 1 && ['Valor', 'Blade'].includes(card.domain ?? '')).slice(0, 2).map(card => card.name);
    expect(creationProblems(data, choices)).toEqual([]);
    expect(creationProblems(data, { ...choices, stances: [tier4[0], tier1[0]] }).some(p => p.includes('stance'))).toBe(true);
    const c = buildCharacter(data, choices);
    expect(c.knownStances).toEqual(tier1.slice(0, 2));
    const rec = { level: 2, advancements: [{ type: 'combo' as const }, { type: 'evasion' as const }], experience: 'Veteran',
      card: levelUpCards(data, c, 2)[0].name, stances: [tier2[0]] };
    expect(levelUpProblems(data, c, rec)).toEqual([]);
    applyLevelUp(data, c, rec);
    expect(c.knownStances).toEqual([...tier1.slice(0, 2), tier2[0]]);
    expect(comboDie(c)).toBe(6);
    expect(levelUpProblems(data, c, { level: 3, advancements: [], stances: [tier4[0]] }).some(p => p.includes('stance'))).toBe(true);
    expect(stanceProblems(martialStances(c), [tier1[0], tier1[0]], 2, 1)).toHaveLength(1);
  });
});
