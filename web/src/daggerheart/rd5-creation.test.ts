// Task RD5: creation, burden and import from v2 sources. The maintained catalogs hold the entries that declare `creation`,
// `ignoreWeaponBurden` and martial stances as v2 now; the v1 originals (the archive) are the oracle: creation, level-up, the
// known-stance list and the hands check give the same sheets from either. v1's declaration readers are retired (task M2c): what
// they gave for the archived catalogs is recorded in `rd5-v1-oracle.json` (from v1's code) and compared here.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { loadCatalog } from '../automation-v2/catalog';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { rollEventContext, rollEventData } from '../automation-v2/roll-event';
import { runRule, type RuntimeContext } from '../automation-v2/runtime';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { readAutomationState } from './automation-state';
import { martialStances, missingStanceChoices, setKnownStances, stanceProblems } from './brawler';
import { creationGrant, ignoresBurden, stanceCatalog } from './creation-declarations';
import { handsUsed, ignoresWeaponBurden, tierOf, type CharacterSheet } from './data';
import { derivedStats } from './engine';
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
const ORACLE = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/rd5-v1-oracle.json',
  import.meta.url)), 'utf8')) as Record<string, unknown>;
/** What v1's code gave for the archived catalogs (`rd5-v1-oracle.json`, recorded before task M2c retired its readers). */
function oracle<T>(key: string): T {
  if (!Object.hasOwn(ORACLE, key)) throw new Error(`No recorded v1 result for ${key}`);
  return structuredClone(ORACLE[key]) as T;
}
type Allowances = ReturnType<typeof creationAllowances>;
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
  it('reads the v2 steps, never v1 fields (task M2c)', () => {
    expect(creationGrant({ creation: { hp: 1 } })).toBeUndefined();
    expect(creationGrant({ rules: [{ id: 'creation', trigger: { type: 'passive' }, steps: [{ type: 'creation', stress: 1 }] }] })).toEqual({ stress: 1 });
    // A conditional rule is not a declaration.
    expect(creationGrant({ rules: [{ id: 'x', trigger: { type: 'passive' }, condition: true, steps: [{ type: 'creation', stress: 1 }] }] })).toBeUndefined();
    expect(ignoresBurden({ ignoreWeaponBurden: true })).toBe(false);
    expect(stanceCatalog({ stances: [{ name: 'Reliable', tier: 1, effect: { name: 'Reliable', kind: 'buff' } }] })).toEqual([]);
    expect(ignoresBurden({ rules: [{ id: 'x', trigger: { type: 'passive' }, steps: [{ type: 'ignoreWeaponBurden' }] }] })).toBe(true);
    expect(ignoresBurden({ rules: [] })).toBe(false);
    expect(stanceCatalog(undefined)).toEqual([]);
    expect(stanceCatalog({ rules: [] })).toEqual([]);
  });

});

describe('RD5 creation from v2 sources', () => {
  it('moved the entries of the declarations to v2 in the live catalogs', () => {
    const grants = (d: RulesData) => [...d.ancestries, ...d.classes].flatMap(e => [e.automation, ...(e.features ?? []).map(f => f.automation)])
      .filter(a => creationGrant(a) || ignoresBurden(a) || stanceCatalog(a).length);
    expect(oracle<number>('grants')).toBeGreaterThanOrEqual(9);
    expect(grants(live).length).toBe(oracle<number>('grants'));
    expect(grants(live).every(isV2)).toBe(true);
    expect(grants(v1)).toEqual([]);
  });

  it('gives the same allowances, problems and sheets for every class and every ancestry that grants at creation', () => {
    // The derived stats of the v1 sheet no longer apply v1 modifiers (task M2); the live sheet's, which equalled v1's, are pinned.
    const stats: Record<string, unknown> = {};
    for (const name of Object.keys(CLASS_GUIDES)) for (const ancestry of ['Human', 'Giant', 'Simiah', 'Clank', 'Earthkin']) {
      const b = choicesFor(live, name, ancestry);
      const v1Result = oracle<{ allowances: Allowances; problems: string[]; ignoresBurden: boolean; shape: object }>(`creation ${name} ${ancestry}`);
      if (v1Result.allowances.experienceBonus) b.experienceBonusIndex = 0;
      expect(creationAllowances(live, b), `${name} ${ancestry}`).toEqual(v1Result.allowances);
      // v1's Brawler needed no primary weapon only through its retired unarmed weapon (task M2); it had no problems, as the live one.
      expect(creationProblems(live, b), `${name} ${ancestry}`).toEqual(name === 'Brawler' ? [] : v1Result.problems);
      expect(creationIgnoresWeaponBurden(live, b), `${name} ${ancestry}`).toBe(v1Result.ignoresBurden);
      const y = buildCharacter(live, b);
      const shape = (c: CharacterSheet) => ({ hp: c.hp.slots, stress: c.stress.slots, evasion: c.evasion,
        domains: c.domains, loadout: c.loadout.map(card => card.name), hands: handsUsed(c), burden: ignoresWeaponBurden(c),
        experiences: c.experiences, stances: c.knownStances });
      // v1's Brawler held its two-handed unarmed weapon (hands 2), as the live v2 generated weapon does.
      expect(shape(y), `${name} ${ancestry}`).toEqual({ ...v1Result.shape, ...name === 'Brawler' && { hands: 2 } });
      stats[`${name} ${ancestry}`] = derivedStats(y);
    }
    expect(stats).toMatchSnapshot();
  });

  it('applies the creation grants of the subclass foundations (Wizard, Guardian) from v2 sources', () => {
    for (const [className, subclass] of [['Wizard', 'School of Knowledge'], ['Wizard', 'School of War'], ['Guardian', 'Vengeance']] as const) {
      const pick = (d: RulesData) => {
        const ch = { ...choicesFor(d, className), subclass: subclassesOf(d, className).find(s => s.includes(subclass))! };
        return { ...ch, cards: startingCards(d, ch).slice(0, creationAllowances(d, ch).domainCards).map(e => e.name) };
      };
      const b = pick(live);
      const v1Result = oracle<{ allowances: Allowances; hp: number }>(`foundation ${subclass}`);
      expect(isV2(subclassCard(live, b.subclass, 'foundation')!.features!.find(f => creationGrant(f.automation))!.automation), subclass).toBe(true);
      expect(creationAllowances(live, b), subclass).toEqual(v1Result.allowances);
      expect(creationAllowances(live, b).hp + creationAllowances(live, b).domainCards + creationAllowances(live, b).stress, subclass)
        .not.toBe(2);
      expect(buildCharacter(live, b).hp.slots, subclass).toBe(v1Result.hp);
    }
  });

  it('makes the Warrior ignore weapon burden from a v2 class feature in creation and on the sheet', () => {
    const b = choicesFor(live, 'Warrior');
    expect(isV2(live.classes.find(e => e.id === 'warrior')!.features!.find(f => ignoresBurden(f.automation))!.automation)).toBe(true);
    expect(creationIgnoresWeaponBurden(live, b)).toBe(true);
    expect(creationIgnoresWeaponBurden(live, { ...b, className: 'Rogue' })).toBe(false);
    const c = buildCharacter(live, b);
    expect(ignoresWeaponBurden(c)).toBe(true);
    expect(handsUsed(c)).toBe(0);
    expect(oracle<{ shape: { hands: number } }>('creation Warrior Human').shape.hands).toBe(0);
    c.features = c.features.filter(f => !ignoresBurden(f.automation));
    expect(ignoresWeaponBurden(c)).toBe(false);
  });
});

describe('RD5 martial stances from v2 sources', () => {
  const brawler = (d: RulesData, stances = ['Quick', 'Favored']) => ({ ...choicesFor(d, 'Brawler'),
    subclass: subclassesOf(d, 'Brawler').find(s => s.includes('Martial Artist'))!, stances });
  const names = (d: RulesData) => subclassCard(d, brawler(d).subclass, 'foundation')!.features!.flatMap(f => stanceCatalog(f.automation));

  it('reads the same stances (name, tier, text, trait choice) from the v2 declaration as from v1 stances', () => {
    const a = oracle<unknown[]>('stances');
    expect(a.length).toBe(16);
    const shape = (list: ReturnType<typeof names>) => list.map(s => ({ name: s.name, tier: s.tier, text: s.effect.text, chooseTrait: !!s.chooseTrait }));
    expect(shape(names(live))).toEqual(a);
    expect(subclassCard(live, brawler(live).subclass, 'foundation')!.features!.some(f => isV2(f.automation) && stanceCatalog(f.automation).length)).toBe(true);
  });

  it('creates the same Brawler with the chosen stances and rejects the same choices', () => {
    // Only the live Brawler: v1's unarmed weapon (which spared the v1 original a primary weapon) is retired (task M2).
    for (const d of [live]) {
      expect(creationProblems(d, brawler(d))).toEqual([]);
      expect(creationProblems(d, brawler(d, ['Quick']))).toEqual(['Choose 2 different, unknown stances from tier 1 or below.']);
      expect(creationProblems(d, brawler(d, ['Quick', 'Aggressive']))).toEqual(['Choose 2 different, unknown stances from tier 1 or below.']);
      expect(creationProblems(d, brawler(d, ['Quick', 'Quick']))).toEqual(['Choose 2 different, unknown stances from tier 1 or below.']);
    }
    const y = buildCharacter(live, brawler(live));
    const x = oracle<{ knownStances: string[]; martialStances: string[] }>('brawler');
    expect(y.knownStances).toEqual(['Quick', 'Favored']);
    expect(y.knownStances).toEqual(x.knownStances);
    // The v2 source's own state holds the list the shift action reads.
    const source = y.features.find(f => stanceCatalog(f.automation).length && isV2(f.automation))!;
    expect(readAutomationState(y)?.sources[source.instanceId!]?.state?.knownStances).toEqual(['Quick', 'Favored']);
    expect(martialStances(y).map(s => s.name)).toEqual(x.martialStances);
  });

  it('lists the same known stances of the character\'s tier in the known-stance dialog list', () => {
    const y = buildCharacter(live, brawler(live));
    const x = oracle<{ known: unknown[]; missing: number }>('brawler');
    const known = (c: CharacterSheet) => martialStances(c).filter(s => c.knownStances?.includes(s.name) && s.tier <= tierOf(c.level))
      .map(s => [s.name, s.tier, !!s.chooseTrait, s.effect.text]);
    expect(known(y)).toEqual(x.known);
    expect(known(y).map(entry => entry[0])).toEqual(['Favored', 'Quick']);
    expect(missingStanceChoices(y)).toBe(x.missing);
  });

  it('learns a level-up stance into the sheet list and the v2 source state, as v1 does', () => {
    const record = (c: CharacterSheet, d: RulesData, stance: string): LevelUpRecord => ({ level: 2, experience: 'Climber',
      card: levelUpCards(d, c, 2)[0].name, advancements: [{ type: 'hp' }, { type: 'hp' }], stances: [stance] });
    const y = buildCharacter(live, brawler(live));
    const x = oracle<{ count: number; problems: string[]; quick: string[]; grappling: string[]; knownStances: string[]; tier2: string[] }>('levelUp');
    const rec = record(y, live, 'Reliable');
    expect(levelUpStances(live, y, rec).count).toBe(1);
    expect(x.count).toBe(1);
    expect(levelUpProblems(live, y, rec)).toEqual(x.problems);
    expect(levelUpProblems(live, y, record(y, live, 'Quick'))).toEqual(x.quick);
    expect(levelUpProblems(live, y, record(y, live, 'Grappling'))).toEqual(x.grappling);
    expect(x.quick).toContain('Choose 1 different, unknown stance from tier 2 or below.');
    expect(x.grappling).toContain('Choose 1 different, unknown stance from tier 2 or below.');
    applyLevelUp(live, y, rec);
    expect(y.knownStances).toEqual(['Quick', 'Favored', 'Reliable']);
    expect(y.knownStances).toEqual(x.knownStances);
    const source = y.features.find(f => stanceCatalog(f.automation).length && isV2(f.automation))!;
    expect(readAutomationState(y)?.sources[source.instanceId!]?.state?.knownStances).toEqual(['Quick', 'Favored', 'Reliable']);
    // The stances a later level-up offers.
    const tier2 = (c: CharacterSheet, d: RulesData) => levelUpStances(d, c, { level: 5, advancements: [] }).catalog.filter(s => s.tier <= tierOf(5)).map(s => s.name);
    expect(tier2(y, live)).toEqual(x.tier2);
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
    const y = bard(live);
    const levelUp = (d: RulesData): LevelUpRecord => ({ level: 5, experience: 'x', card: levelUpCards(d, y, 5)[0].name, advancements: [
      { type: 'multiclass', multiclass: { className: 'Brawler', domain: 'Bone', subclass: subclassesOf(d, 'Brawler').find(s => s.includes('Martial Artist'))! } }],
    stances: ['Quick', 'Favored'] });
    const x = oracle<{ count: number; tiers: number[] }>('multiclass');
    expect(x).toMatchObject({ count: 2 });
    expect(x.tiers.every(tier => tier === 1)).toBe(true);
    expect(levelUpStances(live, y, levelUp(live))).toMatchObject({ count: 2 });
    expect(levelUpStances(live, y, levelUp(live)).catalog.every(s => s.tier === 1)).toBe(true);
  });
});

describe('RD5 stance list of a v2 source whose record is seeded short', () => {
  const shortSheet = () => {
    const d = live;
    const ch = { ...choicesFor(d, 'Brawler'), subclass: subclassesOf(d, 'Brawler').find(s => s.includes('Martial Artist'))!, stances: ['Quick', 'Favored'] };
    const c = buildCharacter(d, ch);
    c.resources = { focus: 3 };
    setKnownStances(c, ['Quick']); // an existing character whose record holds fewer stances than it should
    return c;
  };
  const shift = async (c: CharacterSheet, stance: string) => {
    const { sources } = sheetSources(c);
    const options: string[][] = [];
    const ctx: RuntimeContext = { ...sheetContext(c, { sources }), createId: () => 'effect-1',
      interactions: { choose: request => { options.push(request.options.map(option => option.id)); return [stance]; } } };
    const result = await runRule(ctx, sources.find(source => source.name === 'Stance Fighter')!, 'action-shift');
    return { result, options };
  };

  it('refuses a stance the record does not list, and shifts into it once setKnownStances saved it (the missing-choices dialog)', async () => {
    const c = shortSheet();
    const before = await shift(c, 'Reliable');
    expect(before.result.status).not.toBe('completed');
    // The dialog's "Save N missing stance choices" saves through setKnownStances, never the sheet list alone.
    setKnownStances(c, [...c.knownStances!, 'Reliable']);
    const source = c.features.find(f => stanceCatalog(f.automation).length && isV2(f.automation))!;
    expect(readAutomationState(c)?.sources[source.instanceId!]?.state?.knownStances).toEqual(['Quick', 'Reliable']);
    const after = await shift(c, 'Reliable');
    expect(after.result.status).toBe('completed');
    expect(after.options[0]).toEqual(['Quick', 'Reliable']);
  });

  it('would leave the record short if only the sheet list were written (why every writer uses setKnownStances)', async () => {
    const c = shortSheet();
    c.knownStances = ['Quick', 'Reliable'];
    expect((await shift(c, 'Reliable')).result.status).not.toBe('completed');
  });
});

describe('RD5 Invigorating of the live Stance Fighter', () => {
  // v1 checks the d4 on the host (OnlineSessionServerTest.invigoratingChecksEachAttackOnceCapsFocusAndRequiresItsActiveStance):
  // a 4 gains one Focus up to the cap of 6, any other face reports "No resource gained.", and it needs the Invigorating stance.
  const invigorating = async (face: number, focus: number, stance = true) => {
    const d = live;
    const ch = { ...choicesFor(d, 'Brawler'), subclass: subclassesOf(d, 'Brawler').find(s => s.includes('Martial Artist'))!, stances: ['Quick', 'Favored'] };
    const c = buildCharacter(d, ch);
    c.resources = { focus };
    if (stance) c.effects.push({ id: 'stance', name: 'Invigorating', kind: 'buff', until: 'scene', modifiers: [], stance: true } as never);
    const { sources } = sheetSources(c);
    const ctx: RuntimeContext = { ...sheetContext(c, { sources }), rollDie: () => face };
    const event = { roll: rollEventData(rollEventContext({ kind: 'action', tags: ['attack', 'action'] }), { total: 12 }) };
    const result = await runRule(ctx, sources.find(source => source.name === 'Stance Fighter')!, 'trigger-invigorating', event);
    return { result };
  };

  it.each([[4, 5, 6, 'gains'], [4, 6, 6, 'stays at the cap'], [3, 5, 5, 'gains nothing on a 3'], [3, 6, 6, 'gains nothing on a 3 at the cap']])(
    'd4 = %i at Focus %i leaves Focus %i (%s)', async (face, focus, expected) => {
      const { result } = await invigorating(face, focus);
      expect(result.status).toBe('completed');
      if (result.status !== 'completed') return;
      const change = result.operations.find(op => op.type === 'change');
      const final = change ? (change as unknown as { after: number }).after : focus;
      expect(final).toBe(expected);
      if (face !== 4) expect(result.reports).toEqual(['No resource gained.']);
    });
});

describe('RD5 unrecognized stance declarations', () => {
  const declared = (options: unknown[], steps: unknown[] = []) => ({ rules: [
    { id: 'stances', trigger: { type: 'passive' }, steps: [{ type: 'state', id: 'knownStances', valueType: { array: 'string', maxItems: 1000 }, initial: [] }] },
    { id: 'shift', trigger: { type: 'action' }, steps: [{ type: 'choose', prompt: 'Shift', options, min: 1, max: 1, as: 'stance' }, ...steps] }] });
  const mode = (name: string) => ({ type: 'setMode', group: 'stance', mode: name, effect: { key: name, name, kind: 'buff', duration: 'scene', text: name } });

  it('warns once about a stance without a tier condition (read as tier 1) and one without a mode, instead of reading it silently', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    try {
      const automation = declared([{ id: 'Plain', label: 'Plain' }, { id: 'Orphan', label: 'Orphan', condition: { expr: 'actor.tier >= 2' } }], [mode('Plain')]);
      expect(stanceCatalog(automation).map(s => [s.name, s.tier])).toEqual([['Plain', 1]]);
      expect(stanceCatalog(automation)).toHaveLength(1);
      expect(warn).toHaveBeenCalledTimes(1);
      expect(String(warn.mock.calls[0][0])).toContain('no "actor.tier >= N" condition');
      expect(stanceCatalog(declared([]))).toEqual([]);
      expect(String(warn.mock.calls[1][0])).toContain('no choose step "stance"');
    } finally { warn.mockRestore(); }
  });
});
