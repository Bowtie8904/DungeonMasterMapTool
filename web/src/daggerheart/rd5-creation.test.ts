// Task RD5: creation, burden and import from v2 sources. The maintained catalogs hold the entries that declare `creation`,
// `ignoreWeaponBurden` and martial stances as v2 now; the v1 originals (the archive) are the oracle: creation, level-up, the
// known-stance list and the hands check give the same sheets from either.
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { loadCatalog } from '../automation-v2/catalog';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { readAutomationState } from './automation-state';
import { martialStances, missingStanceChoices, setKnownStances, stanceProblems } from './brawler';
import { creationGrant, ignoresBurden, stanceCatalog } from './creation-declarations';
import { handsUsed, ignoresWeaponBurden, tierOf, type CharacterSheet } from './data';
import { derivedStats } from './engine';
import { describeAutomation } from './compendium';
import { CLASS_GUIDES } from './guide';
import {
  applyLevelUp, buildCharacter, creationAllowances, creationCompanionRules, creationIgnoresWeaponBurden, elementChoices, creationProblems, emptyChoices, guideFor,
  levelUpCards, levelUpProblems, levelUpStances, startingCards, starterGear, subclassCard, subclassesOf, suggestedTraits,
  type RulesData,
} from './rules';
import type { LevelUpRecord } from './data';

const CATALOGS = ['classes', 'ancestries', 'communities', 'weapons', 'armor', 'consumables', 'domain-cards', 'transformations', 'items'] as const;
const dataFrom = (read: (name: string) => string): RulesData => {
  const [classes, ancestries, communities, weapons, armor, consumables, cards, transformations, items] = CATALOGS
    .map(name => JSON.parse(read(`${name}.json`)).entries);
  return { classes, ancestries, communities, weapons, armor, consumables, cards, transformations, items };
};
const v1 = dataFrom(v1CatalogText);
const live = dataFrom(liveCatalogText);
const isV2 = (automation: unknown) => !!automation && typeof automation === 'object' && Object.hasOwn(automation, 'rules');

function choicesFor(d: RulesData, className: string, ancestry = 'Human') {
  const g = guideFor(className);
  const ch = emptyChoices();
  ch.className = className;
  ch.subclass = subclassesOf(d, className)[0];
  ch.ancestry = ancestry;
  ch.community = d.communities[0].name;
  ch.traits = suggestedTraits(g);
  ch.primary = g.primary || starterGear(d.weapons).find(e => e.weapon?.slot === 'primary' && e.weapon.burden === 'One-Handed')!.name;
  ch.secondary = g.secondary;
  ch.armor = g.armor || starterGear(d.armor)[0].name;
  ch.experiences = ['Tavern brawler', 'Bookworm'];
  ch.name = 'Test';
  ch.element = subclassCard(d, ch.subclass, 'foundation')?.features?.flatMap(f => elementChoices(f.automation))[0];
  if (creationCompanionRules(d, ch)) ch.companion = { name: 'Ash', animal: 'Wolf', attack: 'Bite', damageType: 'phys', experiences: ['Scout', 'Loyal'] };
  ch.cards = startingCards(d, ch).slice(0, creationAllowances(d, ch).domainCards).map(e => e.name);
  return ch;
}

describe('RD5 conversion of creation and ignoreWeaponBurden', () => {
  const convert = (input: unknown, category = 'classes') => convertV1Automation(input, category as never, '/automation');
  const rejected = (input: unknown, category = 'classes') => {
    try { convert(input, category); } catch (error) { return (error as CatalogValidationError).diagnostics[0]; }
    throw new Error('expected a rejection');
  };

  it('turns creation into a code-owned passive declaration of one step and ignoreWeaponBurden likewise', () => {
    expect(convert({ creation: { hp: 1, domainCards: -1, domains: ['Blade'], experienceBonus: 2 } }).rules).toEqual([
      { id: 'creation', trigger: { type: 'passive' }, steps: [{ type: 'creation', hp: 1, domainCards: -1, domains: ['Blade'], experienceBonus: 2 }] }]);
    expect(convert({ ignoreWeaponBurden: true }, 'ancestries').rules).toEqual([
      { id: 'ignore-weapon-burden', trigger: { type: 'passive' }, steps: [{ type: 'ignoreWeaponBurden' }] }]);
  });

  it('reads an empty creation and a false burden flag as absent, as v1 does', () => {
    expect(convert({ creation: {} }).rules).toEqual([]);
    expect(convert({ ignoreWeaponBurden: false }).rules).toEqual([]);
  });

  it('rejects what the declaration cannot hold without a loss', () => {
    expect(rejected({ creation: { hp: 1.5 } })).toMatchObject({ code: 'v1-bounds', path: '/automation/creation/hp' });
    expect(rejected({ creation: { hp: 101 } })).toMatchObject({ code: 'v1-bounds' });
    expect(rejected({ creation: { speed: 1 } })).toMatchObject({ code: 'v1-unsupported' });
    expect(rejected({ creation: { domains: [''] } })).toMatchObject({ code: 'v1-shape' });
    expect(rejected({ ignoreWeaponBurden: 'yes' })).toMatchObject({ code: 'v1-shape' });
    // v1 reads them from a class, subclass, ancestry, community or transformation only.
    expect(rejected({ creation: { hp: 1 } }, 'domain-cards')).toMatchObject({ code: 'v1-ambiguous' });
    expect(rejected({ ignoreWeaponBurden: true }, 'weapons')).toMatchObject({ code: 'v1-ambiguous' });
  });

  it('validates the declarations in a source of the right category, once, and refuses them anywhere else', () => {
    const entry = (category: string, rules: unknown[]) => ({ format: 'dmmap-daggerheart', version: 2, category, label: 'Fixtures',
      entries: [{ id: 'example', name: 'Example', automation: { rules } }] });
    const rule = (id: string, step: unknown, extra: object = {}) => ({ id, trigger: { type: 'passive' }, steps: [step], ...extra });
    const problems = (category: string, rules: unknown[]) => {
      try { loadCatalog(entry(category, rules)); return []; }
      catch (error) { return (error as CatalogValidationError).diagnostics.map(item => `${item.code}: ${item.message}`); }
    };
    const both = [rule('a', { type: 'creation', hp: 1 }), rule('b', { type: 'ignoreWeaponBurden' })];
    for (const category of ['classes', 'ancestries', 'communities', 'transformations']) expect(problems(category, both), category).toEqual([]);
    for (const category of ['domain-cards', 'weapons', 'items'])
      expect(problems(category, both)[0], category).toMatch(/^context: creation and ignoreWeaponBurden/);
    expect(problems('classes', [rule('a', { type: 'creation', hp: 1 }, { condition: { expr: 'true' } })])[0]).toMatch(/^context: creation and ignoreWeaponBurden/);
    expect(problems('classes', [rule('a', { type: 'creation', hp: 1 }), rule('b', { type: 'creation', stress: 1 })])[0]).toMatch(/^duplicate/);
    expect(problems('classes', [rule('a', { type: 'creation' })])[0]).toMatch(/^schema/);
    expect(problems('classes', [rule('a', { type: 'creation', hp: 1.5 })])[0]).toMatch(/^schema/);
    expect(problems('classes', [rule('a', { type: 'creation', hp: 1, speed: 1 })])[0]).toMatch(/^schema/);
    expect(problems('classes', [{ id: 'a', trigger: { type: 'action' }, steps: [{ type: 'ignoreWeaponBurden' }] }])[0]).toMatch(/^context/);
  });
});

describe('RD5 reading the declarations', () => {
  it('reads v1 fields and v2 steps alike', () => {
    expect(creationGrant({ creation: { hp: 1 } })).toEqual({ hp: 1 });
    expect(creationGrant({ rules: [{ id: 'creation', trigger: { type: 'passive' }, steps: [{ type: 'creation', stress: 1 }] }] })).toEqual({ stress: 1 });
    // A conditional rule is not a declaration.
    expect(creationGrant({ rules: [{ id: 'x', trigger: { type: 'passive' }, condition: true, steps: [{ type: 'creation', stress: 1 }] }] })).toBeUndefined();
    expect(ignoresBurden({ ignoreWeaponBurden: true })).toBe(true);
    expect(ignoresBurden({ rules: [{ id: 'x', trigger: { type: 'passive' }, steps: [{ type: 'ignoreWeaponBurden' }] }] })).toBe(true);
    expect(ignoresBurden({ rules: [] })).toBe(false);
    expect(stanceCatalog(undefined)).toEqual([]);
    expect(stanceCatalog({ rules: [] })).toEqual([]);
  });

  it('describes a v2 source\'s creation grant in the compendium text', () => {
    const entries = (d: RulesData) => d.ancestries.find(e => e.name === 'Giant')!.features!.flatMap(f => describeAutomation(f.automation));
    expect(entries(live)).toEqual(entries(v1));
    expect(entries(live)).toContain('At creation: HP +1');
  });
});

describe('RD5 creation from v2 sources', () => {
  it('moved the entries of the declarations to v2 in the live catalogs', () => {
    const grants = (d: RulesData) => [...d.ancestries, ...d.classes].flatMap(e => [e.automation, ...(e.features ?? []).map(f => f.automation)])
      .filter(a => creationGrant(a) || ignoresBurden(a) || stanceCatalog(a).length);
    expect(grants(v1).length).toBeGreaterThanOrEqual(9);
    expect(grants(live).length).toBe(grants(v1).length);
    expect(grants(live).every(isV2)).toBe(true);
    expect(grants(v1).some(isV2)).toBe(false);
  });

  it('gives the same allowances, problems and sheets for every class and every ancestry that grants at creation', () => {
    for (const name of Object.keys(CLASS_GUIDES)) for (const ancestry of ['Human', 'Giant', 'Simiah', 'Clank', 'Earthkin']) {
      const [a, b] = [v1, live].map(d => choicesFor(d, name, ancestry));
      const clank = creationAllowances(v1, a).experienceBonus;
      if (clank) { a.experienceBonusIndex = 0; b.experienceBonusIndex = 0; }
      expect(creationAllowances(live, b), `${name} ${ancestry}`).toEqual(creationAllowances(v1, a));
      expect(creationProblems(live, b), `${name} ${ancestry}`).toEqual(creationProblems(v1, a));
      expect(creationIgnoresWeaponBurden(live, b), `${name} ${ancestry}`).toBe(creationIgnoresWeaponBurden(v1, a));
      const [x, y] = [buildCharacter(v1, a), buildCharacter(live, b)];
      const shape = (c: CharacterSheet) => ({ stats: derivedStats(c), hp: c.hp.slots, stress: c.stress.slots, evasion: c.evasion,
        domains: c.domains, loadout: c.loadout.map(card => card.name), hands: handsUsed(c), burden: ignoresWeaponBurden(c),
        experiences: c.experiences, stances: c.knownStances });
      expect(shape(y), `${name} ${ancestry}`).toEqual(shape(x));
    }
  });

  it('applies the creation grants of the subclass foundations (Wizard, Guardian) from v2 sources', () => {
    for (const [className, subclass] of [['Wizard', 'School of Knowledge'], ['Wizard', 'School of War'], ['Guardian', 'Vengeance']] as const) {
      const pick = (d: RulesData) => {
        const ch = { ...choicesFor(d, className), subclass: subclassesOf(d, className).find(s => s.includes(subclass))! };
        return { ...ch, cards: startingCards(d, ch).slice(0, creationAllowances(d, ch).domainCards).map(e => e.name) };
      };
      const [a, b] = [pick(v1), pick(live)];
      expect(isV2(subclassCard(live, b.subclass, 'foundation')!.features!.find(f => creationGrant(f.automation))!.automation), subclass).toBe(true);
      expect(creationAllowances(live, b), subclass).toEqual(creationAllowances(v1, a));
      expect(creationAllowances(live, b).hp + creationAllowances(live, b).domainCards + creationAllowances(live, b).stress, subclass)
        .not.toBe(2);
      expect(buildCharacter(live, b).hp.slots, subclass).toBe(buildCharacter(v1, a).hp.slots);
    }
  });

  it('makes the Warrior ignore weapon burden from a v2 class feature in creation and on the sheet', () => {
    const [a, b] = [v1, live].map(d => choicesFor(d, 'Warrior'));
    expect(isV2(live.classes.find(e => e.id === 'warrior')!.features!.find(f => ignoresBurden(f.automation))!.automation)).toBe(true);
    expect(creationIgnoresWeaponBurden(live, b)).toBe(true);
    expect(creationIgnoresWeaponBurden(live, { ...b, className: 'Rogue' })).toBe(false);
    const c = buildCharacter(live, b);
    expect(ignoresWeaponBurden(c)).toBe(true);
    expect(handsUsed(c)).toBe(0);
    expect(handsUsed(buildCharacter(v1, a))).toBe(0);
    c.features = c.features.filter(f => !ignoresBurden(f.automation));
    expect(ignoresWeaponBurden(c)).toBe(false);
  });
});

describe('RD5 martial stances from v2 sources', () => {
  const brawler = (d: RulesData, stances = ['Quick', 'Favored']) => ({ ...choicesFor(d, 'Brawler'),
    subclass: subclassesOf(d, 'Brawler').find(s => s.includes('Martial Artist'))!, stances });
  const names = (d: RulesData) => subclassCard(d, brawler(d).subclass, 'foundation')!.features!.flatMap(f => stanceCatalog(f.automation));

  it('reads the same stances (name, tier, text, trait choice) from the v2 declaration as from v1 stances', () => {
    const [a, b] = [names(v1), names(live)];
    expect(a.length).toBe(16);
    const shape = (list: typeof a) => list.map(s => ({ name: s.name, tier: s.tier, text: s.effect.text, chooseTrait: !!s.chooseTrait }));
    expect(shape(b)).toEqual(shape(a));
    expect(subclassCard(live, brawler(live).subclass, 'foundation')!.features!.some(f => isV2(f.automation) && stanceCatalog(f.automation).length)).toBe(true);
  });

  it('creates the same Brawler with the chosen stances and rejects the same choices', () => {
    for (const d of [v1, live]) {
      expect(creationProblems(d, brawler(d))).toEqual([]);
      expect(creationProblems(d, brawler(d, ['Quick']))).toEqual(['Choose 2 different, unknown stances from tier 1 or below.']);
      expect(creationProblems(d, brawler(d, ['Quick', 'Aggressive']))).toEqual(['Choose 2 different, unknown stances from tier 1 or below.']);
      expect(creationProblems(d, brawler(d, ['Quick', 'Quick']))).toEqual(['Choose 2 different, unknown stances from tier 1 or below.']);
    }
    const [x, y] = [v1, live].map(d => buildCharacter(d, brawler(d)));
    expect(y.knownStances).toEqual(['Quick', 'Favored']);
    expect(y.knownStances).toEqual(x.knownStances);
    // The v2 source's own state holds the list the shift action reads.
    const source = y.features.find(f => stanceCatalog(f.automation).length && isV2(f.automation))!;
    expect(readAutomationState(y)?.sources[source.instanceId!]?.state?.knownStances).toEqual(['Quick', 'Favored']);
    expect(martialStances(y).map(s => s.name)).toEqual(martialStances(x).map(s => s.name));
  });

  it('lists the same known stances of the character\'s tier in the known-stance dialog list', () => {
    const [x, y] = [v1, live].map(d => buildCharacter(d, brawler(d)));
    const known = (c: CharacterSheet) => martialStances(c).filter(s => c.knownStances?.includes(s.name) && s.tier <= tierOf(c.level))
      .map(s => [s.name, s.tier, !!s.chooseTrait, s.effect.text]);
    expect(known(y)).toEqual(known(x));
    expect(known(y).map(entry => entry[0])).toEqual(['Favored', 'Quick']);
    expect(missingStanceChoices(y)).toBe(missingStanceChoices(x));
  });

  it('learns a level-up stance into the sheet list and the v2 source state, as v1 does', () => {
    const record = (c: CharacterSheet, d: RulesData, stance: string): LevelUpRecord => ({ level: 2, experience: 'Climber',
      card: levelUpCards(d, c, 2)[0].name, advancements: [{ type: 'hp' }, { type: 'hp' }], stances: [stance] });
    const [x, y] = [v1, live].map(d => buildCharacter(d, brawler(d)));
    for (const [c, d] of [[x, v1], [y, live]] as const) {
      const rec = record(c, d, 'Reliable');
      expect(levelUpStances(d, c, rec).count).toBe(1);
      expect(levelUpProblems(d, c, rec)).toEqual([]);
      expect(levelUpProblems(d, c, record(c, d, 'Quick'))).toContain('Choose 1 different, unknown stance from tier 2 or below.');
      expect(levelUpProblems(d, c, record(c, d, 'Grappling'))).toContain('Choose 1 different, unknown stance from tier 2 or below.');
      applyLevelUp(d, c, rec);
    }
    expect(y.knownStances).toEqual(['Quick', 'Favored', 'Reliable']);
    expect(y.knownStances).toEqual(x.knownStances);
    const source = y.features.find(f => stanceCatalog(f.automation).length && isV2(f.automation))!;
    expect(readAutomationState(y)?.sources[source.instanceId!]?.state?.knownStances).toEqual(['Quick', 'Favored', 'Reliable']);
    // The stances a later level-up offers.
    const tier2 = (c: CharacterSheet, d: RulesData) => levelUpStances(d, c, { level: 5, advancements: [] }).catalog.filter(s => s.tier <= tierOf(5)).map(s => s.name);
    expect(tier2(y, live)).toEqual(tier2(x, v1));
  });

  it('saves a stance list through setKnownStances for a sheet with a v2 source', () => {
    const c = buildCharacter(live, brawler(live));
    setKnownStances(c, ['Quick']);
    expect(c.knownStances).toEqual(['Quick']);
    const source = c.features.find(f => stanceCatalog(f.automation).length && isV2(f.automation))!;
    expect(readAutomationState(c)?.sources[source.instanceId!]?.state?.knownStances).toEqual(['Quick']);
    expect(stanceProblems(martialStances(c), ['Reliable'], 1, 1, c.knownStances)).toEqual([]);
  });

  it('chooses the multiclass Martial Artist stances from the v2 declaration at a level-up', () => {
    const bard = (d: RulesData) => buildCharacter(d, { ...choicesFor(d, 'Bard'), subclass: subclassesOf(d, 'Bard')[0] });
    const [x, y] = [v1, live].map(d => bard(d));
    const levelUp = (d: RulesData): LevelUpRecord => ({ level: 5, experience: 'x', card: levelUpCards(d, x, 5)[0].name, advancements: [
      { type: 'multiclass', multiclass: { className: 'Brawler', domain: 'Bone', subclass: subclassesOf(d, 'Brawler').find(s => s.includes('Martial Artist'))! } }],
    stances: ['Quick', 'Favored'] });
    for (const [c, d] of [[x, v1], [y, live]] as const) {
      expect(levelUpStances(d, c, levelUp(d))).toMatchObject({ count: 2 });
      expect(levelUpStances(d, c, levelUp(d)).catalog.every(s => s.tier === 1)).toBe(true);
    }
  });
});
