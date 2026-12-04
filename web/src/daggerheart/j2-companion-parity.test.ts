// Task J2: the companion lifecycle. v1's Beastbound Ranger (`Automation.companion`, `companionTraining`, the companion actions,
// `requiresCompanion` and Loyal Friend's `companionIntercept`/`companionArmored`) converts to `companion` and `companionTraining`
// declarations, the `companionAvailable()`/`companionTraining(id)` expressions, the `companionStress` track and the
// `companionIntercept` mitigation declaration. These tests run companion.ts, damage.ts and the v2 runtime on a sheet built from
// the served (v2) catalog and compare rules, training, Hope slots, damage, rescue, mitigation, actions, blockers, reports and roll
// triggers with what v1's code produced on the v1 sheet (v1's companion fallback retired, task M2d: frozen as literals below). A
// reuse fixture ("Familiar") shows a differently named companion with other statistics, ladders and option IDs using the same
// declarations.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1Catalog } from '../catalog-fixtures';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type CompanionTraining } from './data';
import { applyRest, syncDerived } from './engine';
import { applyCompanionTraining, armoredTraining, buildCompanion, companionAvailable, companionEntitlements, companionFeatures,
  companionHopeTraining, companionRules, companionWeapon, markCompanionDamage, optionCapabilities, rescueTraining, resolveBonded } from './companion';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker } from './damage';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule, type RuntimeSource } from '../automation-v2/runtime';
import { actionReport, commitRuns, ruleBlocker, rollTriggerViews } from '../automation-v2/surfaces';
import { buildRequestBatch } from '../automation-v2/batch';
import { rollEventContext, rollEventData } from '../automation-v2/roll-event';
import type { Automation } from '../automation-v2/schema';
import { validateCatalog } from '../automation-v2/validate';
import type { Automation as V1Automation } from '../automation-v2/v1-types';

import { withTexts } from '../automation-v2/test-texts';
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/j2-companion-batches.json', import.meta.url));
type Feature = { name: string; text?: string; automation?: V1Automation };
type Entry = { id: string; kind: string; stage?: string; features?: Feature[] };
/** The v1 Beastbound entries (the converter's input, and the reference for the declared companion). */
const classes = v1Catalog<{ entries: Entry[] }>('classes').entries;
/** The served catalog's entries, whose Ranger and Beastbound automation is v2. */
const served = (JSON.parse(liveCatalogText('classes')) as { entries: Entry[] }).entries;
const BEASTBOUND = ['ranger-beastbound-foundation', 'ranger-beastbound-specialization', 'ranger-beastbound-mastery'];
const choices = { name: 'Ash', animal: 'Wolf', attack: 'Bite', damageType: 'phys' as const, experiences: ['Scout', 'Loyal'] };

/** A level-8 Beastbound Ranger with every Beastbound feature, from the served catalog. */
function ranger(): CharacterSheet {
  const c = emptyCharacter('Ranger');
  c.className = 'Ranger'; c.subclass = 'Beastbound'; c.level = 8; c.hp.slots = 6; c.mancer!.done = true;
  c.features = ['ranger', ...BEASTBOUND].flatMap(id => {
    const entry = served.find(item => item.id === id)!;
    return (entry.features ?? []).map(f =>
      ({ ...structuredClone(f), text: f.text ?? '', source: entry.kind === 'class' ? 'Class feature - Ranger' : `Subclass ${entry.stage} - Beastbound` }));
  });
  c.traits[0].spellcast = true; c.traits[0].mod = 2;
  c.activeArmor = { name: 'Leather', score: 3, tier: 1 };
  c.companion = buildCompanion(choices, companionRules(c)!);
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const sheet = (setup?: (c: CharacterSheet) => void): CharacterSheet => {
  const c = ranger(); setup?.(c); syncDerived(c); expect(syncAutomationState(c)).toBeUndefined(); return c;
};
const train = (c: CharacterSheet, picks: CompanionTraining[]) => applyCompanionTraining(c, picks, picks.length);

// ---- what v1's companion code produced on the v1 sheet (v1 fallback retired, task M2d) ----
/** v1's companion as built, then with its stress, damage, range and the rest of each scenario. */
const v1Companion = (fields: Record<string, unknown> = {}) => ({ name: 'Ash', animal: 'Wolf', attack: 'Bite', damageType: 'phys',
  experiences: ['Scout', 'Loyal'], experienceStats: [{ name: 'Scout', mod: 2 }, { name: 'Loyal', mod: 2 }], training: [],
  stress: { slots: 3, total: 6, on: 0 }, evasion: 10, damage: 'd6', range: 'Melee', bondedAttempted: false, ...fields });
/** v1 read the capabilities from the option ID alone: Light in the Dark one Hope slot, Armored, Bonded the rescue. */
const V1_CAPABILITIES = (id: string) => ({ hope: id === 'light-in-the-dark' ? 1 : 0, armored: id === 'armored', rescue: id === 'bonded' });
/** v1's companion, Hope, entitlements, weapon, features and capabilities after training every PICKS at level 8 (Hope 5). */
const V1_TRAINED = {
  companion: v1Companion({ experienceStats: [{ name: 'Scout', mod: 2 }, { name: 'Loyal', mod: 3 }],
    training: [{ id: 'intelligent', experience: 1 }, { id: 'vicious', increase: 'damage' }, { id: 'vicious', increase: 'range' },
      { id: 'light-in-the-dark' }, { id: 'resilient' }, { id: 'resilient' }, { id: 'aware' }, { id: 'armored' }, { id: 'bonded' },
      { id: 'creature-comfort' }],
    stress: { slots: 5, total: 6, on: 0 }, evasion: 12, damage: 'd8', range: 'Very Close' }),
  hope: { slots: 7, total: 7, on: 5 },
  entitlements: { training: 0, experiences: 5 },
  weapon: { generated: 'companion', name: 'Ash: Bite', slot: 'Primary', hands: 1, damageType: 'phys', trait: 'Agility', range: 'Very Close',
    damage: 'd8', tier: 1, feature: { name: 'Companion', text: "Commands use your Spellcast trait. Attacks inherit your applicable benefits, including Ranger's Focus." } },
  features: ['Intelligent', 'Light in the Dark', 'Creature Comfort', 'Armored', 'Vicious', 'Resilient', 'Bonded', 'Aware'],
  hopeTraining: [{ name: 'Light in the Dark', slots: 1 }],
};
/** v1's entitlements of an untrained companion at levels 1, 4 and 8. */
const V1_ENTITLEMENTS: Record<number, { training: number; experiences: number }> =
  { 1: { training: 3, experiences: 2 }, 4: { training: 6, experiences: 3 }, 8: { training: 10, experiences: 5 } };
/** v1's companion damage lines: Armored untrained, Armored trained, then four Stress marks. */
const V1_MARKS = ['Armored requires an available owner Armor Slot.', 'Armored: marked one owner Armor Slot instead of companion Stress.',
  'Ash: marked 1 Stress.', 'Ash: marked 1 Stress.', 'Ash: marked 1 Stress. Unavailable until the start of the next long rest.',
  'Your companion is unavailable until the next long rest.'];
/** v1 Bonded at the last HP with one companion Stress marked, by die face. */
const V1_RESCUE: Record<number, { report: string; hpOn: number }> = {
  6: { report: 'Bonded: Ash rolls 6, 6; marks 2 Stress. Cleared your last HP; return to the scene. Companion unavailable until the next long rest.', hpOn: 5 },
  3: { report: 'Bonded: Ash rolls 3, 3; marks 2 Stress. No rescue. Companion unavailable until the next long rest.', hpOn: 6 },
};
/** v1's Creature Comfort actions (comfortHope, comfortStress): their IDs and confirmation. */
const V1_COMFORT_ACTIONS = ['hope', 'stress'].map(id => ({ id, confirm: 'Confirm you have a quiet moment to give your companion love and attention.' }));

const PICKS: CompanionTraining[] = [{ id: 'intelligent', experience: 1 }, { id: 'vicious', increase: 'damage' }, { id: 'vicious', increase: 'range' },
  { id: 'light-in-the-dark' }, { id: 'resilient' }, { id: 'resilient' }, { id: 'aware' }, { id: 'armored' }, { id: 'bonded' },
  { id: 'creature-comfort' }];

function v2Source(c: CharacterSheet, name: string): { sources: RuntimeSource[]; source: RuntimeSource } {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return { sources, source: sources.find(item => item.name === name)! };
}

describe('J2 conversion', () => {
  it('converts every Beastbound entry to valid v2 declarations', () => {
    for (const id of BEASTBOUND) {
      const entry = classes.find(item => item.id === id)!;
      const features = entry.features!.filter(f => f.automation).map(f => ({ name: f.name,
        automation: convertV1Automation(structuredClone(f.automation), 'classes', '/automation') }));
      expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id, name: id, features }] })).not.toThrow();
    }
    const v2 = ranger();
    const rules = companionRules(v2) as unknown as { type: string; options: { id: string; armored?: true; rescue?: true; stat?: string; value?: number }[] };
    expect(rules.type).toBe('companion');
    expect(rules.options.filter(o => o.armored).map(o => o.id)).toEqual(['armored']);
    expect(rules.options.filter(o => o.rescue).map(o => o.id)).toEqual(['bonded']);
    expect(rules.options.filter(o => o.stat === 'hope').map(o => [o.id, o.value])).toEqual([['light-in-the-dark', 1]]);
  });

  it('declares the same companion rules and option capabilities as v1', () => {
    const two = companionRules(ranger())!;
    // v1 declared the companion as the foundation's `automation.companion` (the frozen v1 catalog).
    const one = classes.find(item => item.id === 'ranger-beastbound-foundation')!.features!
      .map(f => (f.automation as { companion?: typeof two } | undefined)?.companion).find(Boolean)!;
    const { type, options, ...rest } = two as typeof two & { type: string };
    expect(type).toBe('companion');
    const { options: v1Options, ...v1Rest } = one;
    expect(v1Rest).toEqual({ evasion: 10, stress: 3, maxStress: 6, damage: 'd6', range: 'Melee', dice: ['d6', 'd8', 'd10', 'd12'],
      ranges: ['Melee', 'Very Close', 'Close', 'Far', 'Very Far'] });
    expect(rest).toEqual(v1Rest);
    expect(options.map(o => [o.id, o.name, o.text, o.max, o.choose])).toEqual(v1Options.map(o => [o.id, o.name, o.text, o.max, o.choose]));
    expect(options.map(o => optionCapabilities(o))).toEqual(v1Options.map(o => V1_CAPABILITIES(o.id)));
  });

  it('rejects the v1 option forms whose behaviour came from the option ID alone', () => {
    const convert = (options: unknown[]) => () => convertV1Automation({ companion: { evasion: 10, stress: 3, maxStress: 6, damage: 'd6',
      range: 'Melee', dice: ['d6'], ranges: ['Melee'], options } }, 'classes', '/automation');
    expect(convert([{ id: 'light-in-the-dark', name: 'L', text: '', max: 1, stat: 'evasion', value: 1 }])).toThrow(/beside its stat/);
    expect(convert([{ id: 'light-in-the-dark', name: 'L', text: '', max: 1, stat: 'hope', value: 2 }])).toThrow(/whatever its value/);
    expect(convert([{ id: 'glow', name: 'G', text: '', max: 1, stat: 'hope', value: 1 }])).toThrow(/ignores a Hope stat/);
    expect(convert([{ id: 'odd', name: 'O', text: '', max: 1, value: 1 }])).toThrow(/value only with a stat/);
    expect(convert([{ id: 'x', name: 'X', text: '', max: 1 }, { id: 'x', name: 'Y', text: '', max: 1 }])).toThrow(/listed twice/);
    // v1's defaults: a stress stat without value adds one slot, an evasion stat adds nothing.
    const rule = (convert([{ id: 'tough', name: 'T', text: '', max: 1, stat: 'stress' }, { id: 'quick', name: 'Q', text: '', max: 1, stat: 'evasion' }])() as Automation).rules[0];
    expect(rule.steps[0]).toMatchObject({ options: [{ stat: 'stress', value: 1 }, { stat: 'evasion', value: 0 }] });
  });

  it('rejects a companion action beside fields v1 reports after it, and on roll options', () => {
    expect(() => convertV1Automation({ actions: [{ id: 'a', label: 'A', companion: 'comfortStress', steps: [{ op: 'clear', resource: 'hope', amount: 1 }] }] },
      'classes', '/automation')).toThrow(/comfortStress/);
    expect(() => convertV1Automation({ rollOptions: [{ id: 'o', label: 'O', roll: 'action', companion: 'comfortHope' }] }, 'classes', '/automation'))
      .toThrow(/companion/);
    // requiresCompanion converts everywhere v1's actionBlocker reads it.
    const auto = convertV1Automation({ rollOptions: [{ id: 'o', label: 'O', roll: 'action', value: 1, requiresCompanion: true }],
      rollTriggers: [{ id: 't', label: 'T', on: 'companion', requiresCompanion: true }] }, 'classes', '/automation');
    expect(auto.rules.find(rule => rule.id === 'option-o')!.steps[0]).toEqual({ type: 'require', when: { expr: 'companionAvailable()' }, unavailable: 'Your companion is unavailable' });
    const trigger = auto.rules.find(rule => rule.id === 'trigger-t')!;
    expect(trigger.trigger).toMatchObject({ on: 'source:companion' });
    expect(trigger.condition).toEqual({ expr: '(companionAvailable())' });
  });

  it('keeps an effect that requires the companion only while it is available', () => {
    const auto = convertV1Automation({ actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect', effect: { name: 'Pack', kind: 'buff', requiresCompanion: true } }] }] },
      'classes', '/automation');
    const effect = (auto.rules[0].steps.find(step => step.type === 'applyEffect') as { effect: { while?: unknown } }).effect;
    expect(effect.while).toEqual({ expr: 'companionAvailable()' });
  });
});

describe('J2 companion lifecycle parity', () => {
  it('trains, entitles and syncs Hope, the companion weapon and its features exactly as v1', () => {
    const v2 = sheet(c => { c.hope.on = 5; });
    train(v2, PICKS); syncDerived(v2); syncDerived(v2);
    expect(v2.companion).toEqual(V1_TRAINED.companion);
    expect(v2.hope).toEqual(V1_TRAINED.hope);
    expect(companionEntitlements(v2)).toEqual(V1_TRAINED.entitlements);
    expect(companionWeapon(v2)).toEqual(V1_TRAINED.weapon);
    expect(companionFeatures(v2).map(f => f.name)).toEqual(V1_TRAINED.features);
    expect(companionHopeTraining(v2)).toEqual(V1_TRAINED.hopeTraining);
    expect(armoredTraining(v2)).toBe('Armored');
    expect(rescueTraining(v2)).toBe('Bonded');
  });

  it('counts the extra training of Expert and Advanced Training from v2 declarations', () => {
    for (const level of [1, 4, 8])
      expect(companionEntitlements(sheet(c => { c.level = level; }))).toEqual(V1_ENTITLEMENTS[level]);
  });

  it('marks companion damage, Armored and the lockout like v1', () => {
    const v2 = sheet();
    const run = (c: CharacterSheet, armored: boolean) => { try { return markCompanionDamage(c, armored); } catch (error) { return (error as Error).message; } };
    const lines = [run(v2, true)];
    train(v2, [{ id: 'armored' }]);
    lines.push(run(v2, true));
    for (let i = 0; i < 4; i++) lines.push(run(v2, false));
    expect(lines).toEqual(V1_MARKS);
    expect([v2.companion, v2.armorTrack]).toEqual([v1Companion({ training: [{ id: 'armored' }], stress: { slots: 3, total: 6, on: 3 }, unavailable: true }),
      { slots: 3, total: 12, on: 1 }]);
    expect(companionAvailable(v2)).toBe(false);
  });

  it.each([6, 3])('resolves the last-HP rescue like v1 Bonded (die %i)', face => {
    const v2 = sheet(c => { c.hp.on = c.hp.slots; });
    expect(resolveBonded(v2, () => face)).toBeUndefined();
    train(v2, [{ id: 'bonded' }]); v2.companion!.stress.on = 1;
    expect(resolveBonded(v2, () => face)).toBe(V1_RESCUE[face].report);
    expect([v2.hp, v2.companion]).toEqual([{ slots: 6, total: 12, on: V1_RESCUE[face].hpOn },
      v1Companion({ training: [{ id: 'bonded' }], stress: { slots: 3, total: 6, on: 3 }, bondedAttempted: true, unavailable: true })]);
  });
});

// ---- what v1 produced (v1 retired, task M2) ----
/** What v1's damage dialog listed and applied for Loyal Friend: 9 physical damage at 5 of 6 marked HP, Armor 3, companion Stress 3. */
const loyalLabels = [['Loyal Friend: companion intercepts', true, false], ['Loyal Friend: Armored companion intercepts', true, true]];
const hpTrack = (on: number) => ({ slots: 6, total: 12, on });
const armorTrack = (on: number) => ({ slots: 3, total: 12, on });
const companionStress = (on: number) => ({ slots: 3, total: 6, on });
const taken = (hp: number, ...lines: string[]) => [`DAMAGE TAKEN\nRanger\n9 physical damage · Minor · ${hp} HP marked`, ...lines].join('\n');
const refused = (reason: string, unavailable = false) => ({ labels: loyalLabels, blocker: reason, hp: 1, inactive: [reason], error: null,
  report: taken(1), tracks: [hpTrack(6), armorTrack(0), companionStress(0), unavailable] });
const V1_LOYAL_FRIEND: Record<string, unknown> = {
  'an available companion': { labels: loyalLabels, blocker: 'No uses left until a long rest', hp: 0, inactive: [], error: null,
    report: taken(0, '• Used Loyal Friend: companion intercepts', '• Ash: marked 1 Stress.'),
    tracks: [hpTrack(5), armorTrack(0), companionStress(1), false] },
  'an unavailable companion': refused('Your companion is unavailable', true),
  'Armored untrained': refused('Your companion has not learned Armored'),
  'Armored trained': { labels: loyalLabels, blocker: 'No uses left until a long rest', hp: 0, inactive: [], error: null,
    report: taken(0, '• Used Loyal Friend: Armored companion intercepts', '• Paid 1 Armor Slot',
      '• Armored: marked one owner Armor Slot instead of companion Stress for Loyal Friend.'),
    tracks: [hpTrack(5), armorTrack(1), companionStress(0), false] },
  'Armored with every Armor Slot marked': { labels: loyalLabels, blocker: null, hp: 0, inactive: [], error: 'Not enough free Armor Slots',
    report: null, tracks: [hpTrack(5), armorTrack(3), companionStress(0), false] },
  'the use spent': refused('No uses left until a long rest'),
};
type ComfortOutcome = { blocker: string | null; lines?: string[]; tracks?: number[] };
/** v1's Creature Comfort (comfortHope, comfortStress): its blocker, log lines and the Hope, Stress and companion Stress it left. */
const V1_COMFORT: Record<string, ComfortOutcome[]> = {
  'owner and companion Stress marked': [{ blocker: null, lines: ['gained 1 Hope'], tracks: [3, 2, 2] },
    { blocker: null, lines: ['cleared 1 owner Stress and 1 companion Stress'], tracks: [2, 1, 1] }],
  'no owner Stress': [{ blocker: null, lines: ['gained 1 Hope'], tracks: [3, 0, 1] },
    { blocker: null, lines: ['cleared 0 owner Stress and 1 companion Stress'], tracks: [2, 0, 0] }],
  'no companion Stress, full Hope': [{ blocker: null, lines: ['gained 0 Hope'], tracks: [6, 1, 0] },
    { blocker: null, lines: ['cleared 1 owner Stress and 0 companion Stress'], tracks: [6, 0, 0] }],
  'an unavailable companion': [{ blocker: 'Your companion is unavailable' }, { blocker: 'Your companion is unavailable' }],
  'the rest use spent': [{ blocker: 'No uses left until a rest' }, { blocker: 'No uses left until a rest' }],
};
/** The Companion roll triggers v1 offered on the command roll. */
const V1_BUILD: Record<string, string[]> = { 'an available companion': ['build-on-companion'], 'a Fear result': [], 'an unavailable companion': [] };

describe('J2 Loyal Friend mitigation parity', () => {
  const scenarios: [string, (c: CharacterSheet) => void, 'loyal-friend' | 'loyal-friend-armored'][] = [
    ['an available companion', () => undefined, 'loyal-friend'],
    ['an unavailable companion', c => { c.companion!.unavailable = true; }, 'loyal-friend'],
    ['Armored untrained', () => undefined, 'loyal-friend-armored'],
    ['Armored trained', c => train(c, [{ id: 'armored' }]), 'loyal-friend-armored'],
    ['Armored with every Armor Slot marked', c => { train(c, [{ id: 'armored' }]); c.armorTrack.on = c.armorTrack.slots; }, 'loyal-friend-armored'],
    ['the use spent', c => { c.usage['feat:Loyal Friend'] = { used: 1, per: 'longRest' }; }, 'loyal-friend'],
  ];
  it.each(scenarios)('resolves %s like v1', (_name, setup, id) => {
    const v2 = sheet(c => { c.hp.on = 5; setup(c); });
    const outcome = (c: CharacterSheet) => {
      const options = availableMitigations(c).filter(m => m.source === 'Loyal Friend');
      const pick = options.find(m => m.option.id === id || m.option.id === `mitigation-${id}`)!;
      const result = computeDamage(c, options, { damage: 9, type: 'physical', armor: false, selected: new Set([pick.id]) });
      const report = applyDamage(c, result, 'physical', () => 6);
      return { labels: options.map(m => [m.option.label, !!m.option.companionIntercept, !!m.option.companionArmored]),
        blocker: mitigationBlocker(c, pick, 'physical', 9), hp: result.hp, inactive: Object.values(result.inactive), error: result.error,
        report, tracks: [c.hp, c.armorTrack, c.companion!.stress, c.companion!.unavailable ?? false] };
    };
    const result = outcome(v2);
    expect(result).toEqual(V1_LOYAL_FRIEND[_name]);
    if (_name === 'Armored trained') expect(result.report).toContain('Armored: marked one owner Armor Slot instead of companion Stress for Loyal Friend.');
    if (_name === 'an available companion') expect(result.report).toContain('Ash: marked 1 Stress.');
  });

  it('spends the Loyal Friend use shared by the action and the intercepts, as v1', async () => {
    const v2 = sheet(c => { c.hp.on = 5; });
    const { sources, source } = v2Source(v2, 'Loyal Friend');
    const rule = source.automation.rules.find(item => item.id === 'action-use')!;
    // v1's actionBlocker: none, then the unavailable companion's (v1 retired, task M2).
    expect(await ruleBlocker(sheetContext(v2, { sources }), source, rule) ?? null).toBeNull();
    v2.companion!.unavailable = true;
    expect(await ruleBlocker(sheetContext(v2, { sources }), source, rule)).toBe('Your companion is unavailable');
    v2.companion!.unavailable = false;
    const result = await runRule(sheetContext(v2, { sources }), source, 'action-use');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // The sheet logs an action without visible changes as "used" (v1 runAction; v2 the empty report's log line).
    expect(actionReport(sheetContext(v2, { sources }), source, rule, result, { actor: v2.name }).lines.join(', ') || 'used').toBe('used');
    expect(result.state.sources[source.key].counters?.source).toEqual({ used: 1, per: 'longRest' });
  });
});

describe('J2 companion actions and roll triggers', () => {
  const comfort = async (c2: CharacterSheet, index: 0 | 1, expected: ComfortOutcome) => {
    const action = V1_COMFORT_ACTIONS[index];
    const { blocker: v1Blocker, lines: v1Lines, tracks: v1Tracks } = expected;
    const { sources, source } = v2Source(c2, 'Creature Comfort');
    expect(source.kind).toBe('training');
    const rule = source.automation.rules.find(item => item.id === `action-${action.id}`)!;
    const ctx = sheetContext(c2, { sources });
    const v2Blocker = await ruleBlocker(ctx, source, rule) ?? null;
    expect(v2Blocker).toBe(v1Blocker);
    expect(rule.presentation?.confirm).toBe(action.confirm);
    if (v1Blocker) return;
    const result = await runRule(ctx, source, rule.id);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const tracks = result.state.actors.self.tracks;
    expect(actionReport(ctx, source, rule, result, { actor: c2.name }).lines).toEqual(v1Lines);
    expect([tracks.hope.current, tracks.stress.marked, tracks.companionStress?.marked]).toEqual(v1Tracks);
  };
  const states: [string, (c: CharacterSheet) => void][] = [
    ['owner and companion Stress marked', c => { c.stress.on = 2; c.companion!.stress.on = 2; }],
    ['no owner Stress', c => { c.stress.on = 0; c.companion!.stress.on = 1; }],
    ['no companion Stress, full Hope', c => { c.stress.on = 1; c.companion!.stress.on = 0; c.hope.on = c.hope.slots; }],
    ['an unavailable companion', c => { c.companion!.stress.on = c.companion!.stress.slots; }],
    ['the rest use spent', c => { c.usage['feat:Creature Comfort'] = { used: 1, per: 'rest' }; }],
  ];
  it.each(states)('runs Creature Comfort with %s like v1', async (name, setup) => {
    for (const index of [0, 1] as const) {
      const v2 = sheet(c => { train(c, [{ id: 'creature-comfort' }]); c.hope.on = 2; setup(c); });
      await comfort(v2, index, V1_COMFORT[name][index]);
    }
  });

  it.each([[9, 3, 'an available companion'], [2, 7, 'a Fear result'], [9, 3, 'an unavailable companion']] as const)(
    'offers Build on companion success on a command roll with Hope %i and Fear %i (%s) like v1', async (hope, fear, name) => {
      const v2 = sheet(c => { if (name.includes('unavailable')) c.companion!.unavailable = true; });
      const tags = ['companion', 'spellcast', 'action', 'trait:Agility'];
      const { sources } = v2Source(v2, 'Companion');
      const posted = rollEventData(rollEventContext({ kind: 'action', tags }), { total: hope + fear, duality: { hope, fear } });
      const views = await rollTriggerViews(sheetContext(v2, { sources }), sources, posted, { actor: 'self' }, () => ({ actor: v2.name }));
      expect(views.filter(view => view.source.name === 'Companion').map(view => view.rule.id.replace(/^trigger-/, ''))).toEqual(V1_BUILD[name]);
    });

  it("pins the Creature Comfort batches for the host, with v1's resulting Hope, Stress and companion Stress", async () => {
    const scenarios = [];
    // `expected` is the Hope, Stress and companion Stress v1's runAction left (v1 retired, task M2).
    for (const [name, index, setup, expected] of [
      ['comfortStress clears one owner and one companion Stress', 1, (c: CharacterSheet) => { c.stress.on = 2; c.companion!.stress.on = 2; },
        { hopeOn: 2, stressOn: 1, companionStressOn: 1 }],
      ['comfortStress with no owner Stress', 1, (c: CharacterSheet) => { c.stress.on = 0; c.companion!.stress.on = 1; },
        { hopeOn: 2, stressOn: 0, companionStressOn: 0 }],
      ['comfortHope gains one Hope', 0, (c: CharacterSheet) => { c.hope.on = 2; }, { hopeOn: 3, stressOn: 0, companionStressOn: 0 }],
    ] as const) {
      const v2 = sheet(c => { train(c, [{ id: 'creature-comfort' }]); setup(c); });
      const start = structuredClone(v2);
      const { sources, source } = v2Source(v2, 'Creature Comfort');
      const ctx = sheetContext(v2, { sources });
      const rule = source.automation.rules.find(item => item.id === `action-${V1_COMFORT_ACTIONS[index].id}`)!;
      const result = await runRule(ctx, source, rule.id);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      const runs = commitRuns(ctx, sources, source, rule, result, { actor: v2.name });
      const request = buildRequestBatch({ actor: 'self', sources, label: rule.label!, runs }, { self: 'ACTOR' });
      delete request.requestId;
      scenarios.push({ name, start, request, source: source.key, expected });
    }
    if (process.env.UPDATE_J2_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });

  it("pins the Build on companion success batch for the host's live v2 path", async () => {
    const v2 = sheet();
    const { sources, source } = v2Source(v2, 'Companion');
    const ctx = sheetContext(v2, { sources, createId: () => 'j2-build-on-companion' });
    const rule = source.automation.rules.find(item => item.id === 'trigger-build-on-companion')!;
    const tags = ['companion', 'spellcast', 'action'];
    const posted = rollEventData(rollEventContext({ kind: 'action', tags }), { total: 12, duality: { hope: 9, fear: 3 } });
    const result = await runRule(ctx, source, rule.id, { roll: posted });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const runs = commitRuns(ctx, sources, source, rule, result, { actor: v2.name });
    // The host fills in the roll in chat (ROLL_ID/ROLL_TS) the test posts with these faces.
    runs[0].roll = { id: 'ROLL_ID', ts: 0, rolls: [9, 3], total: 12, dice: [] };
    const request = buildRequestBatch({ actor: 'self', sources, label: rule.label!, runs }, { self: 'ACTOR' });
    delete request.requestId;
    const scenario = { start: structuredClone(v2), request };
    const path = FIXTURE.replace('j2-companion-batches.json', 'j2-companion-trigger.json');
    if (process.env.UPDATE_J2_FIXTURE) writeFileSync(path, `${JSON.stringify(scenario, null, 2)}\n`);
    expect(JSON.parse(readFileSync(path, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenario)));
  });

  it('resets the Creature Comfort use on rest and returns the companion on a long rest, as v1', () => {
    const v2 = sheet(c => { train(c, [{ id: 'creature-comfort' }]); c.companion!.stress.on = c.companion!.stress.slots; c.companion!.unavailable = true; });
    applyRest(v2, 'long');
    expect(v2.companion).toEqual(v1Companion({ training: [{ id: 'creature-comfort' }], stress: { slots: 3, total: 6, on: 2 }, unavailable: false }));
    expect(companionAvailable(v2)).toBe(true);
  });
});

describe('J2 reuse: a differently named companion with other parameters', () => {
  /** A Druid with a v2-authored "Familiar" (other statistics, ladders and option IDs) and a "Familiar Bond" that intercepts. */
  function druid(): CharacterSheet {
    const c = emptyCharacter('Druid');
    c.className = 'Druid'; c.level = 3; c.hp.slots = 5; c.mancer!.done = true;
    c.activeArmor = { name: 'Leather', score: 2, tier: 1 };
    const familiar: Automation = { rules: [{ id: 'familiar', trigger: { type: 'passive' }, steps: [{ type: 'companion', evasion: 12, stress: 2,
      maxStress: 3, damage: 'd4', range: 'Close', dice: ['d4', 'd6'], ranges: ['Close', 'Far'], options: [
        { id: 'sparkle', name: 'Sparkle', text: 'Two more Hope slots.', max: 1, stat: 'hope', value: 2 },
        { id: 'tough', name: 'Tough', text: 'Two more Stress slots.', max: 1, stat: 'stress', value: 2 },
        { id: 'plated', name: 'Plated', text: 'An owner Armor Slot instead of Stress.', max: 1, armored: true },
        { id: 'devoted', name: 'Devoted', text: 'Saves you at your last HP.', max: 1, rescue: true },
        { id: 'purr', name: 'Purr', text: 'Calm each other.', max: 1, automation: { rules: [
          { id: 'calm', label: 'Calm', trigger: { type: 'action' }, steps: [
            { type: 'require', when: { expr: 'companionAvailable()' }, unavailable: 'The familiar is away' },
            { type: 'change', resource: { track: 'companionStress' }, operation: 'clear', amount: 'all', as: 'calmed' }] }] } },
      ] }] }] };
    const bond: Automation = { rules: [
      { id: 'bond-training', trigger: { type: 'passive' }, steps: [{ type: 'companionTraining', count: 2 }] },
      { id: 'interpose', label: 'Familiar interposes', trigger: { type: 'event', event: 'damage.before', activation: 'optional' }, steps: [
        { type: 'require', when: { expr: 'companionAvailable()' }, unavailable: 'The familiar is away' },
        { type: 'require', when: { expr: 'companionTraining("plated") > 0' }, unavailable: 'The familiar is not plated' },
        { type: 'spend', resource: { track: 'armor' }, amount: 1 },
        { type: 'damageGate', gate: 'lastHp' },
        { type: 'adjustDamage', operation: 'replaceHp' },
        { type: 'companionIntercept', armored: true }] }] };
    // Task TX2b: with the texts the sheet showed for their rules.
    c.features = [{ name: 'Familiar', source: 'Class feature - Druid', text: '', automation: withTexts(familiar, 'Familiar', 'Druid') as unknown as V1Automation },
      { name: 'Familiar Bond', source: 'Class feature - Druid', text: '', automation: withTexts(bond, 'Familiar Bond', 'Druid') as unknown as V1Automation }];
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: 'druid', name: 'Druid',
      features: c.features.map(f => ({ name: f.name, automation: f.automation as unknown as Automation })) }] })).not.toThrow();
    c.companion = buildCompanion({ name: 'Mote', animal: 'Owl', attack: 'Talon', damageType: 'magic', experiences: ['Watch', 'Fly'] }, companionRules(c)!);
    syncDerived(c);
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('builds, trains and syncs the familiar from its own declaration', () => {
    const c = druid();
    expect(c.companion).toMatchObject({ evasion: 12, stress: { on: 0, slots: 2, total: 3 }, damage: 'd4', range: 'Close' });
    // Levels 1-3 give three picks less the one at creation, plus Familiar Bond's two.
    expect(companionEntitlements(c)).toEqual({ training: 4, experiences: 3 });
    expect(companionWeapon(c)).toMatchObject({ name: 'Mote: Talon', range: 'Close', damage: 'd4', damageType: 'magic' });
    train(c, [{ id: 'sparkle' }, { id: 'tough' }, { id: 'plated' }, { id: 'devoted' }, { id: 'purr' }]);
    syncDerived(c);
    expect(c.hope.total).toBe(8);
    expect(companionHopeTraining(c)).toEqual([{ name: 'Sparkle', slots: 2 }]);
    expect(c.companion!.stress.slots).toBe(3);
    expect(markCompanionDamage(c, true)).toBe('Plated: marked one owner Armor Slot instead of companion Stress.');
    expect(c.armorTrack.on).toBe(1);
  });

  it('rescues, intercepts and runs its trained option through the same code', async () => {
    const c = druid();
    train(c, [{ id: 'plated' }, { id: 'devoted' }, { id: 'purr' }]);
    syncDerived(c); expect(syncAutomationState(c)).toBeUndefined();
    c.hp.on = c.hp.slots - 1;
    const options = availableMitigations(c);
    const interpose = options.find(m => m.source === 'Familiar Bond')!;
    expect(interpose.option).toMatchObject({ companionIntercept: true, companionArmored: true });
    const result = computeDamage(c, options, { damage: 20, type: 'physical', armor: false, selected: new Set([interpose.id]) });
    expect(result.hp).toBe(0);
    expect(applyDamage(c, result, 'physical')).toContain('Plated: marked one owner Armor Slot instead of companion Stress for Familiar Bond.');
    expect([c.hp.on, c.armorTrack.on]).toEqual([c.hp.slots - 1, 1]);
    c.hp.on = c.hp.slots; c.companion!.stress.on = 1;
    expect({ pending: c.pendingDeathRoll, attempted: c.companion!.bondedAttempted, rescue: rescueTraining(c), available: companionAvailable(c) })
      .toEqual({ pending: undefined, attempted: false, rescue: 'Devoted', available: true });
    expect(resolveBonded(c, () => 6)).toMatch(/^Devoted: Mote rolls 6; marks 1 Stress\. Cleared your last HP/);
    c.companion!.unavailable = false; c.companion!.stress.on = 1;
    const { sources, source } = v2Source(c, 'Purr');
    const result2 = await runRule(sheetContext(c, { sources }), source, 'calm');
    if (result2.status !== 'completed') throw new Error(JSON.stringify(result2));
    expect(result2.state.actors.self.tracks.companionStress?.marked).toBe(0);
    c.companion!.unavailable = true;
    expect(await ruleBlocker(sheetContext(c, { sources }), source, source.automation.rules[0])).toBe('The familiar is away');
  });
});
