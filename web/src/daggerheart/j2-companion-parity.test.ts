// Task J2: the companion lifecycle. v1's Beastbound Ranger (`Automation.companion`, `companionTraining`, the companion actions,
// `requiresCompanion` and Loyal Friend's `companionIntercept`/`companionArmored`) converts to `companion` and `companionTraining`
// declarations, the `companionAvailable()`/`companionTraining(id)` expressions, the `companionStress` track and the
// `companionIntercept` mitigation declaration. These tests run v1's real code on the v1 sheet and the same code (companion.ts,
// damage.ts) or the v2 runtime on the converted sheet, and compare rules, training, Hope slots, damage, rescue, mitigation, actions,
// blockers, reports and roll triggers. A reuse fixture ("Familiar") shows a differently named companion with other statistics,
// ladders and option IDs using the same declarations.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { v1Catalog } from '../catalog-fixtures';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type CompanionTraining } from './data';
import { actionBlocker, applyRest, availableRollTriggers, runActionDetailed, syncDerived, type Automation as V1Automation } from './engine';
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

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/j2-companion-batches.json', import.meta.url));
type Feature = { name: string; text?: string; automation?: V1Automation };
type Entry = { id: string; kind: string; stage?: string; features?: Feature[] };
const classes = v1Catalog<{ entries: Entry[] }>('classes').entries;
const BEASTBOUND = ['ranger-beastbound-foundation', 'ranger-beastbound-specialization', 'ranger-beastbound-mastery'];
const choices = { name: 'Ash', animal: 'Wolf', attack: 'Bite', damageType: 'phys' as const, experiences: ['Scout', 'Loyal'] };

/** A level-8 Beastbound Ranger with every Beastbound feature, v1 as in the catalog or (`version` 2) converted. */
function ranger(version: 1 | 2, create = true): CharacterSheet {
  const c = emptyCharacter('Ranger');
  c.className = 'Ranger'; c.subclass = 'Beastbound'; c.level = 8; c.hp.slots = 6; c.mancer!.done = true;
  c.features = ['ranger', ...BEASTBOUND].flatMap(id => {
    const entry = classes.find(item => item.id === id)!;
    return (entry.features ?? []).map(f => {
      const feature = { ...structuredClone(f), text: f.text ?? '', source: entry.kind === 'class' ? 'Class feature - Ranger' : `Subclass ${entry.stage} - Beastbound` };
      if (version === 2 && BEASTBOUND.includes(id) && feature.automation)
        feature.automation = convertV1Automation(structuredClone(feature.automation), 'classes', '/automation') as unknown as V1Automation;
      return feature;
    });
  });
  c.traits[0].spellcast = true; c.traits[0].mod = 2;
  c.activeArmor = { name: 'Leather', score: 3, tier: 1 };
  if (create) c.companion = buildCompanion(choices, companionRules(c)!);
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const both = (setup?: (c: CharacterSheet) => void): [CharacterSheet, CharacterSheet] =>
  [ranger(1), ranger(2)].map(c => { setup?.(c); syncDerived(c); expect(syncAutomationState(c)).toBeUndefined(); return c; }) as [CharacterSheet, CharacterSheet];
const train = (c: CharacterSheet, picks: CompanionTraining[]) => applyCompanionTraining(c, picks, picks.length);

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
    const v2 = ranger(2);
    const rules = companionRules(v2) as unknown as { type: string; options: { id: string; armored?: true; rescue?: true; stat?: string; value?: number }[] };
    expect(rules.type).toBe('companion');
    expect(rules.options.filter(o => o.armored).map(o => o.id)).toEqual(['armored']);
    expect(rules.options.filter(o => o.rescue).map(o => o.id)).toEqual(['bonded']);
    expect(rules.options.filter(o => o.stat === 'hope').map(o => [o.id, o.value])).toEqual([['light-in-the-dark', 1]]);
  });

  it('declares the same companion rules and option capabilities as v1', () => {
    const [v1, v2] = both();
    const one = companionRules(v1)!, two = companionRules(v2)!;
    const { type, options, ...rest } = two as typeof two & { type: string };
    expect(type).toBe('companion');
    const { options: v1Options, ...v1Rest } = one;
    expect(rest).toEqual(v1Rest);
    expect(options.map(o => [o.id, o.name, o.text, o.max, o.choose])).toEqual(v1Options.map(o => [o.id, o.name, o.text, o.max, o.choose]));
    expect(options.map(o => optionCapabilities(two, o))).toEqual(one.options.map(o => optionCapabilities(one, o)));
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
    const [v1, v2] = both(c => { c.hope.on = 5; });
    for (const c of [v1, v2]) { train(c, PICKS); syncDerived(c); syncDerived(c); }
    expect(v2.companion).toEqual(v1.companion);
    expect(v2.hope).toEqual(v1.hope);
    expect(v2.hope.total).toBe(7);
    expect(companionEntitlements(v2)).toEqual(companionEntitlements(v1));
    expect(companionWeapon(v2)).toEqual(companionWeapon(v1));
    expect(companionFeatures(v2).map(f => f.name)).toEqual(companionFeatures(v1).map(f => f.name));
    expect(companionHopeTraining(v2)).toEqual(companionHopeTraining(v1));
    expect(armoredTraining(v2)).toBe('Armored');
    expect(rescueTraining(v2)).toBe('Bonded');
  });

  it('counts the extra training of Expert and Advanced Training from v2 declarations', () => {
    for (const level of [1, 4, 8]) {
      const [v1, v2] = both(c => { c.level = level; });
      expect(companionEntitlements(v2)).toEqual(companionEntitlements(v1));
    }
  });

  it('marks companion damage, Armored and the lockout like v1', () => {
    const [v1, v2] = both();
    const run = (c: CharacterSheet, armored: boolean) => { try { return markCompanionDamage(c, armored); } catch (error) { return (error as Error).message; } };
    expect(run(v2, true)).toBe(run(v1, true));
    for (const c of [v1, v2]) train(c, [{ id: 'armored' }]);
    expect(run(v2, true)).toBe(run(v1, true));
    for (let i = 0; i < 4; i++) expect(run(v2, false)).toBe(run(v1, false));
    expect([v2.companion, v2.armorTrack]).toEqual([v1.companion, v1.armorTrack]);
    expect(companionAvailable(v2)).toBe(false);
  });

  it.each([6, 3])('resolves the last-HP rescue like v1 Bonded (die %i)', face => {
    const [v1, v2] = both(c => { c.hp.on = c.hp.slots; });
    expect(resolveBonded(v2, () => face)).toBeUndefined();
    for (const c of [v1, v2]) { train(c, [{ id: 'bonded' }]); c.companion!.stress.on = 1; }
    expect(resolveBonded(v2, () => face)).toBe(resolveBonded(v1, () => face));
    expect([v2.hp, v2.companion]).toEqual([v1.hp, v1.companion]);
  });
});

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
    const [v1, v2] = both(c => { c.hp.on = 5; setup(c); });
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
    expect(result).toEqual(outcome(v1));
    if (_name === 'Armored trained') expect(result.report).toContain('Armored: marked one owner Armor Slot instead of companion Stress for Loyal Friend.');
    if (_name === 'an available companion') expect(result.report).toContain('Ash: marked 1 Stress.');
  });

  it('spends the Loyal Friend use shared by the action and the intercepts, as v1', async () => {
    const [v1, v2] = both(c => { c.hp.on = 5; });
    const auto = v1.features.find(f => f.name === 'Loyal Friend')!.automation!;
    const { sources, source } = v2Source(v2, 'Loyal Friend');
    const rule = source.automation.rules.find(item => item.id === 'action-use')!;
    expect(await ruleBlocker(sheetContext(v2, { sources }), source, rule) ?? null).toBe(actionBlocker(v1, 'feat:Loyal Friend', auto, auto.actions![0]));
    v1.companion!.unavailable = true; v2.companion!.unavailable = true;
    expect(await ruleBlocker(sheetContext(v2, { sources }), source, rule)).toBe(actionBlocker(v1, 'feat:Loyal Friend', auto, auto.actions![0]));
    expect(await ruleBlocker(sheetContext(v2, { sources }), source, rule)).toBe('Your companion is unavailable');
    v1.companion!.unavailable = false; v2.companion!.unavailable = false;
    const lines = runActionDetailed(v1, 'feat:Loyal Friend', auto, auto.actions![0], 'Loyal Friend');
    const result = await runRule(sheetContext(v2, { sources }), source, 'action-use');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // The sheet logs an action without visible changes as "used" (v1 runAction; v2 the empty report's log line).
    expect(actionReport(sheetContext(v2, { sources }), source, rule, result, { actor: v2.name }).lines.join(', ') || 'used').toBe(lines!.join(', ') || 'used');
    expect(result.state.sources[source.key].counters?.source).toEqual({ used: 1, per: 'longRest' });
  });
});

describe('J2 companion actions and roll triggers', () => {
  const comfort = async (c1: CharacterSheet, c2: CharacterSheet, index: 0 | 1) => {
    const auto = companionRules(c1)!.options.find(o => o.id === 'creature-comfort')!.automation!;
    const action = auto.actions![index];
    const v1Blocker = actionBlocker(c1, 'feat:Creature Comfort', auto, action);
    const v1Lines = runActionDetailed(c1, 'feat:Creature Comfort', auto, action, action.label);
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
    expect(actionReport(ctx, source, rule, result, { actor: c2.name }).lines).toEqual(v1Lines);
    const tracks = result.state.actors.self.tracks;
    expect([tracks.hope.current, tracks.stress.marked, tracks.companionStress?.marked])
      .toEqual([c1.hope.on, c1.stress.on, c1.companion!.stress.on]);
  };
  const states: [string, (c: CharacterSheet) => void][] = [
    ['owner and companion Stress marked', c => { c.stress.on = 2; c.companion!.stress.on = 2; }],
    ['no owner Stress', c => { c.stress.on = 0; c.companion!.stress.on = 1; }],
    ['no companion Stress, full Hope', c => { c.stress.on = 1; c.companion!.stress.on = 0; c.hope.on = c.hope.slots; }],
    ['an unavailable companion', c => { c.companion!.stress.on = c.companion!.stress.slots; }],
    ['the rest use spent', c => { c.usage['feat:Creature Comfort'] = { used: 1, per: 'rest' }; }],
  ];
  it.each(states)('runs Creature Comfort with %s like v1', async (_name, setup) => {
    for (const index of [0, 1] as const) {
      const [v1, v2] = both(c => { train(c, [{ id: 'creature-comfort' }]); c.hope.on = 2; setup(c); });
      await comfort(v1, v2, index);
    }
  });

  it.each([[9, 3, 'an available companion'], [2, 7, 'a Fear result'], [9, 3, 'an unavailable companion']] as const)(
    'offers Build on companion success on a command roll with Hope %i and Fear %i (%s) like v1', async (hope, fear, name) => {
      const [v1, v2] = both(c => { if (name.includes('unavailable')) c.companion!.unavailable = true; });
      const tags = ['companion', 'spellcast', 'action', 'trait:Agility'];
      const v1Ids = availableRollTriggers(v1, { source: tags.join(','), hope, fear, total: hope + fear })
        .filter(item => item.source === 'Companion').map(item => item.trigger.id);
      const { sources } = v2Source(v2, 'Companion');
      const posted = rollEventData(rollEventContext({ kind: 'action', tags }), { total: hope + fear, duality: { hope, fear } });
      const views = await rollTriggerViews(sheetContext(v2, { sources }), sources, posted, { actor: 'self' }, () => ({ actor: v2.name }));
      expect(views.filter(view => view.source.name === 'Companion').map(view => view.rule.id.replace(/^trigger-/, ''))).toEqual(v1Ids);
    });

  it("pins the Creature Comfort batches for the host, with v1's resulting Hope, Stress and companion Stress", async () => {
    const scenarios = [];
    for (const [name, index, setup] of [
      ['comfortStress clears one owner and one companion Stress', 1, (c: CharacterSheet) => { c.stress.on = 2; c.companion!.stress.on = 2; }],
      ['comfortStress with no owner Stress', 1, (c: CharacterSheet) => { c.stress.on = 0; c.companion!.stress.on = 1; }],
      ['comfortHope gains one Hope', 0, (c: CharacterSheet) => { c.hope.on = 2; }],
    ] as const) {
      const [v1, v2] = both(c => { train(c, [{ id: 'creature-comfort' }]); setup(c); });
      const start = structuredClone(v2);
      const auto = companionRules(v1)!.options.find(o => o.id === 'creature-comfort')!.automation!;
      runActionDetailed(v1, 'feat:Creature Comfort', auto, auto.actions![index], auto.actions![index].label);
      const { sources, source } = v2Source(v2, 'Creature Comfort');
      const ctx = sheetContext(v2, { sources });
      const rule = source.automation.rules.find(item => item.id === `action-${auto.actions![index].id}`)!;
      const result = await runRule(ctx, source, rule.id);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      const runs = commitRuns(ctx, sources, source, rule, result, { actor: v2.name });
      const request = buildRequestBatch({ actor: 'self', sources, label: rule.label!, runs }, { self: 'ACTOR' });
      delete request.requestId;
      scenarios.push({ name, start, request, source: source.key,
        expected: { hopeOn: v1.hope.on, stressOn: v1.stress.on, companionStressOn: v1.companion!.stress.on } });
    }
    if (process.env.UPDATE_J2_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });

  it("pins the Build on companion success batch for the host's live v2 path", async () => {
    const [, v2] = both();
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
    const [v1, v2] = both(c => { train(c, [{ id: 'creature-comfort' }]); c.companion!.stress.on = c.companion!.stress.slots; c.companion!.unavailable = true; });
    for (const c of [v1, v2]) applyRest(c, 'long');
    expect(v2.companion).toEqual(v1.companion);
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
    c.features = [{ name: 'Familiar', source: 'Class feature - Druid', text: '', automation: familiar as unknown as V1Automation },
      { name: 'Familiar Bond', source: 'Class feature - Druid', text: '', automation: bond as unknown as V1Automation }];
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
