// Creation, burden and martial stances from automation sources: the `creation` and `ignoreWeaponBurden` declarations and the
// martial stance declaration, read by creation, level-up, the known-stance list and the hands check. The test class
// "Test Creation Class" ignores weapon burden and grants a Stress at creation, its subclass "Test Creation Class: Grant Path"
// grants at its foundation and "Test Ancestry" grants an HP; "Test Stance Class: Stance Path" declares the stances.
import { describe, expect, it, vi } from 'vitest';
import { testRulesData } from '../test-support/test-catalogs';
import { loadCatalog } from '../automation/catalog';
import { sheetContext, sheetSources } from './automation/dispatch';
import { rollEventContext, rollEventData } from '../automation/roll-event';
import { runRule, type RuntimeContext } from '../automation/runtime';
import { CatalogValidationError } from '../automation/diagnostics';
import { readAutomationState } from './automation-state';
import { martialStances, missingStanceChoices, setKnownStances, stanceProblems } from './brawler';
import { creationGrant, ignoresBurden, stanceCatalog, type Stance } from './creation-declarations';
import { emptyCharacter, handsUsed, ignoresWeaponBurden, tierOf, type CharacterSheet, type Weapon } from './data';
import { syncDerived } from './engine';
import {
  applyLevelUp, buildCharacter, creationAllowances, creationCompanionRules, creationIgnoresWeaponBurden, creationUnarmedWeapon, elementChoices,
  creationProblems, emptyChoices, guideFor, levelUpCards, levelUpProblems, levelUpStances, startingCards, starterGear, subclassCard, subclassesOf,
  suggestedTraits, type RulesData,
} from './rules';
import type { LevelUpRecord } from './data';

const data = (): RulesData => testRulesData();
const STANCE_CLASS = 'Test Stance Class';
const STANCE_SUBCLASS = 'Test Stance Class: Stance Path';
const CREATION_CLASS = 'Test Creation Class';
const isV2 = (automation: unknown) => !!automation && typeof automation === 'object' && Object.hasOwn(automation, 'rules');

function choicesFor(d: RulesData, className: string, ancestry = 'Test Other Ancestry') {
  const g = guideFor(className);
  const ch = emptyChoices();
  ch.className = className;
  ch.subclass = subclassesOf(d, className)[0];
  ch.ancestry = ancestry;
  ch.community = d.communities[0].name;
  ch.traits = suggestedTraits(g);
  ch.primary = creationUnarmedWeapon(d, ch)?.name ?? starterGear(d.weapons).find(e => e.weapon?.slot === 'primary' && e.weapon.burden === 'One-Handed')!.name;
  ch.armor = starterGear(d.armor)[0].name;
  ch.experiences = ['Tavern brawler', 'Bookworm'];
  ch.name = 'Test';
  ch.element = subclassCard(d, ch.subclass, 'foundation')?.features?.flatMap(f => elementChoices(f.automation))[0];
  if (creationCompanionRules(d, ch)) ch.companion = { name: 'Ash', animal: 'Wolf', attack: 'Bite', damageType: 'phys', experiences: ['Scout', 'Loyal'] };
  ch.cards = startingCards(d, ch).slice(0, creationAllowances(d, ch).domainCards).map(e => e.name);
  return ch;
}

describe('creation and ignoreWeaponBurden declarations', () => {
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

describe('reading the declarations', () => {
  it('reads the v2 steps', () => {
    expect(creationGrant({ rules: [{ id: 'creation', trigger: { type: 'passive' }, steps: [{ type: 'creation', stress: 1 }] }] })).toEqual({ stress: 1 });
    // A conditional rule is not a declaration.
    expect(creationGrant({ rules: [{ id: 'x', trigger: { type: 'passive' }, condition: true, steps: [{ type: 'creation', stress: 1 }] }] })).toBeUndefined();
    expect(ignoresBurden({ rules: [{ id: 'x', trigger: { type: 'passive' }, steps: [{ type: 'ignoreWeaponBurden' }] }] })).toBe(true);
    expect(ignoresBurden({ rules: [] })).toBe(false);
    expect(stanceCatalog(undefined)).toEqual([]);
    expect(stanceCatalog({ rules: [] })).toEqual([]);
  });
});

describe('creation from v2 sources', () => {
  it('adds the grants of the class, the subclass foundation and the ancestry to the allowances and the built sheet', () => {
    const d = data();
    const grantPath = subclassesOf(d, CREATION_CLASS).find(name => name.includes('Grant Path'))!;
    const plainPath = subclassesOf(d, CREATION_CLASS).find(name => name.includes('Plain Path'))!;
    const domains = d.classes.find(e => e.name === CREATION_CLASS)!.domains;
    // The class grants 1 Stress, the Grant Path foundation 1 HP and 1 domain card, Test Ancestry 1 HP; the base is 2 domain cards.
    for (const [subclass, ancestry, expected] of [
      [plainPath, 'Test Other Ancestry', { hp: 0, stress: 1, evasion: 0, domainCards: 2, experienceBonus: 0, domains }],
      [grantPath, 'Test Other Ancestry', { hp: 1, stress: 1, evasion: 0, domainCards: 3, experienceBonus: 0, domains }],
      [grantPath, 'Test Ancestry', { hp: 2, stress: 1, evasion: 0, domainCards: 3, experienceBonus: 0, domains }],
    ] as const) {
      const base = choicesFor(d, CREATION_CLASS, ancestry);
      const ch = { ...base, subclass, cards: startingCards(d, { ...base, subclass }).slice(0, expected.domainCards).map(e => e.name) };
      const label = `${subclass} ${ancestry}`;
      expect(creationAllowances(d, ch), label).toEqual(expected);
      expect(creationProblems(d, ch), label).toEqual([]);
      const c = buildCharacter(d, ch);
      const start = d.classes.find(e => e.name === CREATION_CLASS)!;
      expect([c.hp.slots, c.stress.slots, c.loadout.length], label).toEqual([start.startingHp! + expected.hp, 6 + expected.stress, expected.domainCards]);
    }
  });

  it('ignores weapon burden from a v2 class feature in creation and on the sheet, but not for other classes', () => {
    const d = data();
    const b = choicesFor(d, CREATION_CLASS);
    expect(isV2(d.classes.find(e => e.name === CREATION_CLASS)!.features!.find(f => ignoresBurden(f.automation))!.automation)).toBe(true);
    expect(creationIgnoresWeaponBurden(d, b)).toBe(true);
    expect(creationIgnoresWeaponBurden(d, { ...b, className: 'Test Class' })).toBe(false);
    const c = buildCharacter(d, b);
    expect(ignoresWeaponBurden(c)).toBe(true);
    // A two-handed and a one-handed weapon: no hand used while burden is ignored, three without the declaration.
    const primary: Weapon = { name: 'Greatsword', slot: 'Primary', damage: 'd10+3', damageType: 'phys', trait: 'Strength', range: 'Melee', hands: 2, tier: 1 };
    c.activeWeapons = [primary, { ...primary, name: 'Dagger', slot: 'Secondary', damage: 'd8+2', hands: 1 }];
    syncDerived(c);
    expect(handsUsed(c)).toBe(0);
    c.features = c.features.filter(f => !ignoresBurden(f.automation));
    expect(ignoresWeaponBurden(c)).toBe(false);
    expect(handsUsed(c)).toBe(3);
  });

  it('builds a class with a generated weapon holding it as the only active weapon', () => {
    const d = data();
    const ch = { ...choicesFor(d, STANCE_CLASS), stances: tier1(d).slice(0, 2) };
    const unarmed = creationUnarmedWeapon(d, ch)!;
    expect(ch.primary).toBe(unarmed.name);
    expect(creationProblems(d, ch)).toEqual([]);
    const c = buildCharacter(d, ch);
    expect(c.activeWeapons.map(weapon => [weapon.name, weapon.hands])).toEqual([[unarmed.name, 2]]);
    expect(handsUsed(c)).toBe(2);
    expect(creationProblems(d, { ...ch, secondary: starterGear(d.weapons)[0].name })).toContain(`${unarmed.name} requires no other active weapons.`);
  });
});

/** The stances the test subclass declares, as its stance declaration lists them (name, tier, effect text, trait choice). */
const DECLARED = [
  { name: 'Steady', tier: 1, text: 'Test stance: a damage bonus equal to a chosen trait.', chooseTrait: true },
  { name: 'Lucky', tier: 1, text: 'Test stance: on an attack, roll a d4; on a 4 gain a Focus.', chooseTrait: false },
  { name: 'Swift', tier: 1, text: 'Test stance: one more target.', chooseTrait: false },
  { name: 'Sure', tier: 1, text: 'Test stance: +1 Proficiency.', chooseTrait: false },
  { name: 'Bold', tier: 2, text: 'Test stance: -1 Evasion.', chooseTrait: false },
  { name: 'Firm', tier: 2, text: 'Test stance: +2 to damage thresholds.', chooseTrait: false },
  { name: 'Grim', tier: 3, text: 'Test stance: the target marks a Stress.', chooseTrait: false },
  { name: 'Keen', tier: 4, text: 'Test stance: treat a 1 as the highest value.', chooseTrait: false },
];
const declaredStances = (d: RulesData): Stance[] => subclassCard(d, STANCE_SUBCLASS, 'foundation')!.features!.flatMap(f => stanceCatalog(f.automation));
const tier1 = (d: RulesData) => declaredStances(d).filter(s => s.tier === 1).map(s => s.name);
const stanceSource = (c: CharacterSheet) => c.features.find(f => stanceCatalog(f.automation).length && isV2(f.automation))!;
const knownInRecord = (c: CharacterSheet) => readAutomationState(c)?.sources[stanceSource(c).instanceId!]?.state?.knownStances;

describe('martial stances from v2 sources', () => {
  const fighter = (d: RulesData, stances = ['Swift', 'Steady']) => ({ ...choicesFor(d, STANCE_CLASS), subclass: STANCE_SUBCLASS, stances });

  it('reads the stances (name, tier, text, trait choice) from the v2 declaration', () => {
    const shape = (list: Stance[]) => list.map(s => ({ name: s.name, tier: s.tier, text: s.effect.text, chooseTrait: !!s.chooseTrait }));
    expect(shape(declaredStances(data()))).toEqual(DECLARED);
    // The sheet reads the same list from the character's sources.
    const c = emptyCharacter('Fighter');
    c.features = subclassCard(data(), STANCE_SUBCLASS, 'foundation')!.features!.map(f => ({ ...structuredClone(f), source: 'Subclass foundation - Stance Path' }));
    expect(shape(martialStances(c))).toEqual(DECLARED);
  });

  it('creates the character with the chosen stances and rejects other choices', () => {
    const d = data();
    const problem = stanceProblems(declaredStances(d), [], 2, 1)[0];
    expect(creationProblems(d, fighter(d))).toEqual([]);
    expect(creationProblems(d, fighter(d, ['Swift']))).toEqual([problem]);
    expect(creationProblems(d, fighter(d, ['Swift', 'Bold']))).toEqual([problem]);
    expect(creationProblems(d, fighter(d, ['Swift', 'Swift']))).toEqual([problem]);
    const y = buildCharacter(d, fighter(d));
    expect(y.knownStances).toEqual(['Swift', 'Steady']);
    // The source's own state holds the list the shift action reads.
    expect(knownInRecord(y)).toEqual(['Swift', 'Steady']);
    expect(martialStances(y).map(s => s.name)).toEqual(DECLARED.map(s => s.name));
  });

  it('lists the known stances of the character\'s tier in the known-stance dialog list', () => {
    const y = buildCharacter(data(), fighter(data()));
    const known = (c: CharacterSheet) => martialStances(c).filter(s => c.knownStances?.includes(s.name) && s.tier <= tierOf(c.level))
      .map(s => [s.name, s.tier, !!s.chooseTrait, s.effect.text]);
    expect(known(y)).toEqual(DECLARED.filter(s => ['Steady', 'Swift'].includes(s.name)).map(s => [s.name, s.tier, s.chooseTrait, s.text]));
    expect(missingStanceChoices(y)).toBe(0);
  });

  it('learns a level-up stance into the sheet list and the v2 source state', () => {
    const d = data();
    const record = (c: CharacterSheet, stance: string): LevelUpRecord => ({ level: 2, experience: 'Climber',
      card: levelUpCards(d, c, 2)[0].name, advancements: [{ type: 'hp' }, { type: 'hp' }], stances: [stance] });
    const y = buildCharacter(d, fighter(d));
    const problem = stanceProblems(declaredStances(d), [], 1, 2)[0];
    const rec = record(y, 'Sure');
    expect(levelUpStances(d, y, rec).count).toBe(1);
    expect(levelUpProblems(d, y, rec)).toEqual([]);
    expect(levelUpProblems(d, y, record(y, 'Swift'))).toEqual([problem]);
    expect(levelUpProblems(d, y, record(y, 'Grim'))).toEqual([problem]);
    applyLevelUp(d, y, rec);
    expect(y.knownStances).toEqual(['Swift', 'Steady', 'Sure']);
    expect(knownInRecord(y)).toEqual(['Swift', 'Steady', 'Sure']);
    // The stances a later level-up offers: those of its tier and below.
    const offered = levelUpStances(d, y, { level: 5, advancements: [] }).catalog.filter(s => s.tier <= tierOf(5)).map(s => s.name);
    expect(offered).toEqual(DECLARED.filter(s => s.tier <= tierOf(5)).map(s => s.name));
  });

  it('saves a stance list through setKnownStances for a sheet with a v2 source', () => {
    const c = buildCharacter(data(), fighter(data()));
    setKnownStances(c, ['Swift']);
    expect(c.knownStances).toEqual(['Swift']);
    expect(knownInRecord(c)).toEqual(['Swift']);
    expect(stanceProblems(martialStances(c), ['Sure'], 1, 1, c.knownStances)).toEqual([]);
  });

  it('chooses two tier-1 stances of a multiclass stance subclass at a level-up', () => {
    const d = data();
    const y = buildCharacter(d, choicesFor(d, CREATION_CLASS));
    const levelUp: LevelUpRecord = { level: 5, experience: 'x', card: levelUpCards(d, y, 5)[0].name, advancements: [
      { type: 'multiclass', multiclass: { className: STANCE_CLASS, domain: 'Valor', subclass: STANCE_SUBCLASS } }], stances: ['Swift', 'Steady'] };
    const selection = levelUpStances(d, y, levelUp);
    expect(selection.count).toBe(2);
    expect(selection.catalog.map(s => s.name)).toEqual(tier1(d));
  });
});

describe('stance list of a v2 source whose record is seeded short', () => {
  const shortSheet = () => {
    const d = data();
    const c = buildCharacter(d, { ...choicesFor(d, STANCE_CLASS), subclass: STANCE_SUBCLASS, stances: ['Swift', 'Steady'] });
    c.resources = { focus: 3 };
    setKnownStances(c, ['Swift']); // an existing character whose record holds fewer stances than it should
    return c;
  };
  const shift = async (c: CharacterSheet, stance: string) => {
    const { sources } = sheetSources(c);
    const options: string[][] = [];
    const ctx: RuntimeContext = { ...sheetContext(c, { sources }), createId: () => 'effect-1',
      interactions: { choose: request => { options.push(request.options.map(option => option.id)); return [stance]; } } };
    const result = await runRule(ctx, sources.find(source => source.name === stanceSource(c).name)!, 'action-shift');
    return { result, options };
  };

  it('refuses a stance the record does not list, and shifts into it once setKnownStances saved it (the missing-choices dialog)', async () => {
    const c = shortSheet();
    const before = await shift(c, 'Sure');
    expect(before.result.status).not.toBe('completed');
    // The dialog's "Save N missing stance choices" saves through setKnownStances, never the sheet list alone.
    setKnownStances(c, [...c.knownStances!, 'Sure']);
    expect(knownInRecord(c)).toEqual(['Swift', 'Sure']);
    const after = await shift(c, 'Sure');
    expect(after.result.status).toBe('completed');
    expect(after.options[0]).toEqual(['Swift', 'Sure']);
  });

  it('would leave the record short if only the sheet list were written (why every writer uses setKnownStances)', async () => {
    const c = shortSheet();
    c.knownStances = ['Swift', 'Sure'];
    expect((await shift(c, 'Sure')).result.status).not.toBe('completed');
  });
});

describe('a stance roll trigger gaining a resource (Invigorating)', () => {
  // The host checks the d4 too (OnlineSessionServerTest.invigoratingChecksEachAttackOnceCapsFocusAndRequiresItsActiveStance):
  // a 4 gains one Focus up to the cap of 6, any other face reports the rule's report, and it needs its active stance.
  const lucky = async (face: number, focus: number, stance = true) => {
    const d = data();
    const c = buildCharacter(d, { ...choicesFor(d, STANCE_CLASS), subclass: STANCE_SUBCLASS, stances: ['Swift', 'Steady'] });
    c.resources = { focus };
    if (stance) c.effects.push({ id: 'stance', name: 'Lucky', kind: 'buff', until: 'scene', stance: true } as never);
    const { sources } = sheetSources(c);
    const ctx: RuntimeContext = { ...sheetContext(c, { sources }), rollDie: () => face };
    const event = { roll: rollEventData(rollEventContext({ kind: 'action', tags: ['attack', 'action'] }), { total: 12 }) };
    const source = sources.find(item => item.name === stanceSource(c).name)!;
    const rule = source.automation.rules.find(item => item.id === 'trigger-lucky')!;
    const report = JSON.stringify(rule.steps).match(/"text":"([^"]+)"/)![1];
    return { result: await runRule(ctx, source, 'trigger-lucky', event), report };
  };

  it.each([[4, 5, 6, 'gains'], [4, 6, 6, 'stays at the cap'], [3, 5, 5, 'gains nothing on a 3'], [3, 6, 6, 'gains nothing on a 3 at the cap']])(
    'd4 = %i at Focus %i leaves Focus %i (%s)', async (face, focus, expected) => {
      const { result, report } = await lucky(face, focus);
      expect(result.status).toBe('completed');
      if (result.status !== 'completed') return;
      const change = result.operations.find(op => op.type === 'change');
      const final = change ? (change as unknown as { after: number }).after : focus;
      expect(final).toBe(expected);
      if (face !== 4) expect(result.reports).toEqual([report]);
    });
});

describe('unrecognized stance declarations', () => {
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
