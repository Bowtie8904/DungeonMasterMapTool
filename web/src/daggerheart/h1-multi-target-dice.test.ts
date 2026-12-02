// H1: multi-target dice (Deathrun). v1's Deathrun (`EffectDef.deathrun`, `RollOption.deathrun`, `RollTrigger.deathrunResult`, the
// host-written `deathrunRoll`/`deathrunRemaining`) converts to v2 primitives: an `outgoingDamage {proficiency: 1,
// minimumProficiency: 0}` option for the run's first weapon damage roll, whose option tag marks that roll and the weapon dice it
// scales, and after-roll rules that post the roll again without one chosen weapon die (`repostRoll`), end an exhausted run and
// end it on request. The host side (RepostedRolls, the batch and its randomized v1 parity) is in RepostedRollsTest and
// OnlineSessionServerTest.
import { v1CatalogText } from '../catalog-fixtures';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { buildBatch } from '../automation-v2/batch';
import { loadCatalog } from '../automation-v2/catalog';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule, type RuntimeContext, type RuntimeSource } from '../automation-v2/runtime';
import type { Automation as V2Automation, Effect, Rule, Step } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { RollMessage } from '../protocol';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type Weapon } from './data';
import { addEffect, availableRollOptions, availableRollTriggers, derivedStats, unflooredProficiency, type Automation } from './engine';
import { rollContext } from './rollbuttons';
import { postedRoll } from './v2-sheet';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Entry = { id: string; name: string; automation: Automation };
const v1Deathrun = (): Entry => (JSON.parse(v1CatalogText('domain-cards')).entries as Entry[]).find(entry => entry.id === 'deathrun')!;

function convert(automation: unknown, name = 'Deathrun'): V2Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards',
    entries: [{ id: 'card', name, automation }] }).entries[0].automation as V2Automation;
}

function rejection(automation: unknown): string {
  try { convert(automation); } catch (error) {
    if (error instanceof CatalogValidationError) return `${error.diagnostics[0].path.replace('/entries/0/automation', '')}: ${error.diagnostics[0].message}`;
    throw error;
  }
  return 'converted';
}

/** The run effect a converted rule applies. */
function runEffect(automation: V2Automation, rule = 'action-use'): Effect {
  const step = automation.rules.find(item => item.id === rule)!.steps.find((item): item is Extract<Step, { type: 'applyEffect' }> => item.type === 'applyEffect');
  return step!.effect;
}

const TAG = 'option:effect:run:damage';
const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: 'd8', hands: 1, tier: 1 };

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('H1 conversion of v1 Deathrun', () => {
  it('converts the maintained card: the first-roll option, the continuation, the exhausted end and the moved End trigger', () => {
    const automation = convert(v1Deathrun().automation);
    expect(automation.rules.map(rule => rule.id)).toEqual(['action-use', 'option-run', 'option-run-active']);
    for (const rule of ['action-use', 'option-run']) {
      const effect = runEffect(automation, rule);
      const rules = effect.automation!.rules;
      expect(rules.map(item => item.id)).toEqual(['effect-counter', 'action-end', 'option-damage', 'option-damage-exhausted',
        'option-damage-continue', 'trigger-end']);
      const first = rules.find(item => item.id === 'option-damage')!;
      expect(first.trigger).toEqual({ type: 'roll', phase: 'before', on: 'damage', activation: 'optional', audience: 'self', scope: 'any', defaultOn: true });
      expect(first.condition).toEqual({ expr: 'state.counter == 0 && event.roll.weapon && !contains(event.roll.tags, "spelldamage")' });
      expect(first.steps).toEqual([{ type: 'rollModifier', value: 0 }, { type: 'outgoingDamage', proficiency: 1, minimumProficiency: 0 },
        { type: 'setState', state: 'counter', value: { expr: 'state.counter + 1' } }]);
      expect(first.presentation?.optionId).toBe('damage');
      const continued = rules.find(item => item.id === 'option-damage-continue')!;
      expect(continued.label).toBe('Continue Deathrun');
      expect(continued.condition).toEqual({ expr: 'contains(event.roll.tags, optionTag("damage"))' });
      expect(continued.steps[0]).toEqual({ type: 'repostRoll', where: { expr: 'die.kept && die.option == optionTag("damage")' }, count: 1,
        prompt: 'Remove one die from the first damage roll', consequence: 'Removed one chosen weapon die; reused the remaining first-roll damage.',
        unavailable: 'That die was already removed or {source} has no more targets.', as: 'left' });
      const end = rules.find(item => item.id === 'trigger-end')!;
      expect(end.label).toBe('End Deathrun');
      expect(end.texts).toEqual({ chatButton: 'End Deathrun' });
      expect(end.trigger).toEqual({ type: 'roll', phase: 'after', on: 'damage', activation: 'optional', audience: 'self', section: 'feature' });
      expect(end.steps).toEqual([{ type: 'removeEffect', key: 'Deathrun' }]);
    }
    // The converted card validates as a whole (both validators share these shapes, see the conformance fixtures).
    expect(() => loadCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards',
      entries: [{ id: 'deathrun', name: 'Deathrun', automation }] })).not.toThrow();
  });

  it('reuses the conversion for a differently named run with its own option and trigger', () => {
    const effect = { name: 'Chain Lightning', kind: 'buff', counter: { value: 0, max: 10 }, deathrun: true,
      rollOptions: [{ id: 'arc', label: 'Arc damage', roll: 'damage', weapon: 'any', deathrun: true }] };
    const automation = convert({ actions: [{ id: 'cast', label: 'Chain Lightning', steps: [{ op: 'effect', effect }], cost: { stress: 1 } }],
      rollTriggers: [{ id: 'stop', label: 'Stop the chain', on: 'damage', deathrunResult: true, endEffect: 'Chain Lightning' }] }, 'Chain Lightning');
    const rules = runEffect(automation, 'action-cast').automation!.rules;
    expect(rules.map(rule => rule.id)).toEqual(['effect-counter', 'option-arc', 'option-arc-exhausted', 'option-arc-continue', 'trigger-stop']);
    expect(rules.find(rule => rule.id === 'option-arc')!.trigger).toEqual({ type: 'roll', phase: 'before', on: 'damage',
      activation: 'optional', audience: 'self', scope: 'any' });
    expect(rules.find(rule => rule.id === 'option-arc-continue')!.label).toBe('Continue Chain Lightning');
    expect(rules.find(rule => rule.id === 'trigger-stop')!.steps).toEqual([{ type: 'removeEffect', key: 'Chain Lightning' }]);
  });

  it('rejects the forms v1 reads differently and the host-written pool of a run in progress', () => {
    const effect = (extra: Record<string, unknown> = {}, option: Record<string, unknown> = {}) => {
      const definition: Record<string, unknown> = { name: 'Run', kind: 'buff', counter: { value: 0, max: 9 }, deathrun: true,
        rollOptions: [{ id: 'damage', label: 'Run damage', roll: 'damage', weapon: 'any', deathrun: true, ...option }], ...extra };
      for (const key of Object.keys(definition)) if (definition[key] === undefined) delete definition[key];
      return { actions: [{ id: 'use', label: 'Run', steps: [{ op: 'effect', effect: definition }] }] };
    };
    expect(rejection(effect())).toBe('converted');
    expect(rejection(effect({ deathrunRoll: { expression: '2d8', total: 9, rolls: [4, 5] } })))
      .toMatch(/^\/actions\/0\/steps\/0\/effect\/deathrunRoll: deathrunRoll is the pool of a run in progress/);
    expect(rejection(effect({ deathrunRemaining: [0] }))).toMatch(/deathrunRemaining is the pool of a run in progress/);
    expect(rejection(effect({ counter: undefined }))).toBe('/actions/0/steps/0/effect/deathrun: v1 counts the damage rolls of a Deathrun on the effect counter; give the effect a counter');
    expect(rejection(effect({}, { value: 2 }))).toMatch(/^\/actions\/0\/steps\/0\/effect\/rollOptions\/0\/value: /);
    expect(rejection(effect({}, { weapon: 'primary' }))).toMatch(/set weapon to "any"$/);
    expect(rejection(effect({ rollOptions: [] }))).toMatch(/exactly one damage roll option with deathrun$/);
    expect(rejection({ ...effect(), rollTriggers: [{ id: 'end', label: 'End', on: 'damage', deathrunResult: true, endEffect: 'Other' }] }))
      .toBe('/rollTriggers/0/deathrunResult: No Deathrun effect of this automation is named by endEffect; v1 offers the trigger only on that run\'s damage rolls');
    expect(rejection({ rollOptions: [{ id: 'x', label: 'X', roll: 'damage', deathrun: true }] })).toMatch(/Unsupported v1 field "deathrun"/);
  });
});

/** A Deathrun damage result in chat: the first roll of the run (3 weapon dice tagged with the run's option) plus 2. */
function result(extra: Partial<RollMessage> = {}): RollMessage {
  return { id: 5, ts: 50, fromId: 'me', from: 'Hero', kind: 'dice', label: 'Sword damage', expression: '3d8+2', rolls: [6, 2, 7],
    total: 17, source: `damage,${TAG}`, actorId: 'hero', weapon: 'Sword',
    breakdown: [{ label: 'Sword damage (Proficiency 3)', expression: '3d8', rolls: [6, 2, 7], total: 15, option: TAG },
      { label: 'Sword damage bonus', expression: '2', rolls: [], total: 2 }], ...extra } as RollMessage;
}

describe('H1 runtime: the continuation posts the roll again without the chosen die', () => {
  const effect = () => runEffect(convert(v1Deathrun().automation));
  async function run(rule: string, m: RollMessage, counter = 1, pick: string[] = ['1']) {
    const c = emptyCharacter('Hero');
    c.activeWeapons.push({ ...SWORD });
    const automation = effect().automation!;
    c.effects.push({ id: 'run', key: 'Deathrun', name: 'Deathrun', kind: 'buff', until: 'manual', automation } as never);
    expect(syncAutomationState(c)).toBeUndefined();
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: { ...c.automationState?.sources,
      'effect:run': { source: { kind: 'effect', name: 'Deathrun' }, state: { counter } } } };
    const source = sheetSources(c).sources.find(item => item.key === 'effect:run')!;
    const asked: unknown[] = [];
    const base = sheetContext(c, { sources: [source] });
    const ctx: RuntimeContext = { ...base, optionTag: (_source, id) => `option:effect:run:${id}`,
      interactions: { choose: async request => { asked.push(request); return pick; } } };
    return { result: await runRule(ctx, source, rule, { roll: postedRoll(c, m)!.roll }), asked, source };
  }

  it('offers the kept weapon dice of a Deathrun result and posts the rest, counting the damage roll', async () => {
    const { result: outcome, asked } = await run('option-damage-continue', result());
    expect(asked).toEqual([{ prompt: 'Remove one die from the first damage roll', min: 1, max: 1,
      options: [{ id: '0', label: 'Die 1: 6' }, { id: '1', label: 'Die 2: 2' }, { id: '2', label: 'Die 3: 7' }] }]);
    expect(outcome.status === 'completed' && outcome.operations).toEqual([
      { type: 'repostRoll', source: 'effect:run', from: 'event-roll', dice: [1],
        consequence: 'Removed one chosen weapon die; reused the remaining first-roll damage.' },
      expect.objectContaining({ type: 'setState', source: 'effect:run', state: 'counter', value: 2 }),
    ]);
  });

  it('ends the run with the result that leaves one weapon die, as v1 ends an exhausted run', async () => {
    const two = result({ rolls: [6, 7], total: 15, expression: '2d8+2',
      breakdown: [{ label: 'Sword damage (Proficiency 3)', expression: '2d8', rolls: [6, 7], total: 13, option: TAG },
        { label: 'Sword damage bonus', expression: '2', rolls: [], total: 2 }] } as Partial<RollMessage>);
    const { result: outcome } = await run('option-damage-continue', two, 2, ['0']);
    expect(outcome.status === 'completed' && outcome.operations.map(op => op.type)).toEqual(['repostRoll', 'setState', 'removeEffect']);
    const exhausted = await run('option-damage-exhausted', result({ rolls: [7], total: 9, expression: '1d8+2',
      breakdown: [{ label: 'Sword damage (Proficiency 3)', expression: '1d8', rolls: [7], total: 7, option: TAG },
        { label: 'Sword damage bonus', expression: '2', rolls: [], total: 2 }] } as Partial<RollMessage>));
    expect(exhausted.result.status === 'completed' && exhausted.result.operations.map(op => op.type)).toEqual(['removeEffect']);
    expect((await run('option-damage-exhausted', result())).result).toMatchObject({ status: 'completed', operations: [] });
  });

  it('offers nothing on other damage rolls and refuses a last die or a Duality roll', async () => {
    expect((await run('option-damage-continue', result({ source: 'damage' }))).result.status).toBe('skipped');
    expect((await run('trigger-end', result({ source: 'damage' }))).result.status).toBe('skipped');
    const last = await run('option-damage-continue', result({ rolls: [7], total: 9, expression: '1d8+2',
      breakdown: [{ label: 'W', expression: '1d8', rolls: [7], total: 7, option: TAG }, { label: 'B', expression: '2', rolls: [], total: 2 }] } as Partial<RollMessage>));
    expect(last.result.status === 'failed' && last.result.diagnostics[0]).toMatchObject({ code: 'unavailable',
      message: 'That die was already removed or Deathrun has no more targets.' });
    const duality = await run('option-damage-continue', result({ kind: 'duality', source: `action,${TAG}`, rolls: [4, 5, 3], expression: '1d12+1d12+1d8',
      breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [4], total: 4 }, { label: 'Fear die', expression: '1d12', rolls: [5], total: 5 },
        { label: 'W', expression: '1d8', rolls: [3], total: 3, option: TAG }] } as Partial<RollMessage>));
    expect(duality.result.status).not.toBe('completed');
  });

  it('maps the chosen dice to the faces of the roll in chat for the host batch', async () => {
    const { result: outcome, source } = await run('option-damage-continue', result(), 1, ['2']);
    if (outcome.status !== 'completed') throw new Error(outcome.status);
    const c = emptyCharacter('Hero');
    const posted = postedRoll(c, result())!;
    const batch = buildBatch(outcome.state, outcome, { actor: 'self', actors: { self: 'hero' }, rule: 'option-damage-continue',
      source, roll: posted.ref });
    expect(batch.operations[0]).toEqual({ type: 'repostRoll', source: 'effect:run', from: 'event-roll', dice: [2],
      consequence: 'Removed one chosen weapon die; reused the remaining first-roll damage.' });
    expect(batch.roll).toEqual({ id: 5, ts: 50, rolls: [6, 2, 7], total: 17 });
  });
});

/** A sheet holding the converted run effect, as the host batch stores an applied v2 effect. */
function runner(proficiency: number, modifier = 0): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.proficiency.on = proficiency;
  if (modifier) c.features = [{ source: 'Class', name: 'Burden', text: '', automation: { modifiers: [{ stat: 'proficiency', value: modifier }] } }];
  c.activeWeapons.push({ ...SWORD });
  const effect = runEffect(convert(v1Deathrun().automation));
  c.effects.push({ id: 'run', key: effect.key, name: effect.name, kind: effect.kind, until: 'manual', source: 'Deathrun',
    automation: effect.automation } as never);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('H1 sheet parity with v1: the first roll of a run', () => {
  /** v1's removed `deathrunProficiency(c, 0)` for a run without a first roll: the unfloored Proficiency plus one. */
  const v1FirstRollDice = (c: CharacterSheet) => unflooredProficiency(c) + 1;

  it.each([[2, 0], [1, -1], [3, 1]])('rolls v1\'s Proficiency + 1 weapon dice (base %i, modifier %i) and tags them for the run', async (base, modifier) => {
    const { body } = installFakeDom();
    const c = runner(base, modifier);
    const rolls: RollRequest[] = [];
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const bus = new SheetBus();
    renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: commit }) as unknown as FakeElement;
    await settle();
    expect(bus.damage?.('Sword')).toBe(true);
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    // v1's row: the source's name and the option's own text.
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().startsWith('Deathrun - Deal damage to each target in turn'))!;
    expect(row.querySelector('input[type="checkbox"]')!.checked).toBe(true);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    const dice = v1FirstRollDice(c);
    expect(rolls[0].expression).toBe(`${dice}d8`);
    if (modifier < 0) expect(derivedStats(c).proficiency + 1).not.toBe(dice);
    expect(rolls[0].source?.split(',')).toEqual(['damage', 'option:effect:run:damage']);
    expect(rolls[0].contributions?.[0]).toMatchObject({ expression: `${dice}d8`, option: 'option:effect:run:damage' });
    const operations = commit.mock.calls.flatMap(call => call[0].runs.flatMap(run => run.result.operations));
    expect(operations).toEqual([expect.objectContaining({ type: 'setState', state: 'counter', value: 1 })]);
  });

  it('keeps a maximized weapon die as a die of the run, as v1 did (Versatile Fighter)', async () => {
    const { body } = installFakeDom();
    const c = runner(2);
    c.features = [{ source: 'Class', name: 'Versatile', text: '', automation: { rollOptions: [
      { id: 'max', label: 'Versatile Fighter', roll: 'damage', maximizeDie: true }] } }];
    expect(syncAutomationState(c)).toBeUndefined();
    const rolls: RollRequest[] = [];
    const bus = new SheetBus();
    renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: async () => true });
    await settle();
    expect(bus.damage?.('Sword')).toBe(true);
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const versatile = dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().includes('Versatile'))!;
    await versatile.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls[0].contributions?.[0]).toMatchObject({ expression: '2d8+8', option: TAG, maximized: [8] });
    // The roll in chat as the host keeps it: the maximized die is the run's third weapon die (v1: three targets for Proficiency 2).
    const m = result({ expression: '2d8+8', rolls: [6, 2], total: 16,
      breakdown: [{ label: 'Sword damage', expression: '2d8+8', rolls: [6, 2], total: 16, option: TAG, maximized: [8] }] } as Partial<RollMessage>);
    const posted = postedRoll(c, m)!;
    expect(posted.roll.dice.map(die => [die.face, die.pool])).toEqual([[6, 'damage'], [2, 'damage'], [8, 'maximized']]);
    expect(posted.ref.dice).toEqual([0, 1, 2]);
  });

  it('refuses the run on a half-Proficiency damage roll (Glancing Blow), as v1\'s host did', async () => {
    const { body } = installFakeDom();
    const c = runner(2);
    const bus = new SheetBus();
    renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: async () => true });
    await settle();
    expect(bus.damage?.('Sword', false, undefined, 0, 0, { submit: async () => true })).toBe(true);
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    expect(dialog.querySelector('div.error')!.text()).toMatch(/cannot be used on a half-Proficiency damage roll\.$/);
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().startsWith('Deathrun'))!;
    await row.querySelector('input[type="checkbox"]')!.toggle(false);
    await settle();
    expect(dialog.querySelector('div.error')!.text()).toBe('');
  });

  it('offers no first roll once the run has rolled', async () => {
    const { body } = installFakeDom();
    const c = runner(2);
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: { ...c.automationState?.sources,
      'effect:run': { source: { kind: 'effect', name: 'Deathrun' }, state: { counter: 1 } } } };
    const bus = new SheetBus();
    renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: async () => true });
    await settle();
    expect(bus.damage?.('Sword')).toBe(true);
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    expect(dialog.querySelectorAll('div.dh-roll-option-row').some(item => item.text().startsWith('Deathrun'))).toBe(false);
  });
});

describe('H1: v1-format Deathrun sources keep their v1 run until task M retires v1', () => {
  /** A sheet with the archived v1 card (its own v1 automation, as a homebrew or stored copy keeps it). */
  function v1Runner() {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.proficiency.on = 2;
    c.hope.on = 5; c.hope.slots = 6;
    c.activeWeapons.push({ ...SWORD });
    const card = v1Deathrun();
    c.loadout = [{ name: 'Deathrun', level: 10, domain: 'Bone', type: 'Ability', recall: 1, text: '', automation: card.automation }];
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('offers the run, rolls the first damage with +1 Proficiency, continues without new dice and ends on a result', async () => {
    const c = v1Runner();
    expect(availableRollOptions(c, ['action', 'attack'], SWORD).map(option => [option.key, option.option.id, option.option.cost]))
      .toContainEqual(['card:Deathrun', 'run', { hope: 3 }]);
    addEffect(c, v1Deathrun().automation.actions![0].steps![0].effect!);
    const effect = c.effects[0];
    expect(availableRollOptions(c, ['damage'], SWORD).some(option => option.option.deathrun)).toBe(true);

    const first = async () => {
      const { body } = installFakeDom();
      const rolls: RollRequest[] = [];
      const bus = new SheetBus();
      renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, supportsDomainCardAutomation: () => true });
      await settle();
      expect(bus.damage?.('Sword')).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      return { rolls, dialog };
    };
    const opening = await first();
    expect(opening.rolls[0].expression).toBe('3d8');
    expect(opening.rolls[0].deathrun).toEqual({ effectId: effect.id, count: 0 });
    expect(opening.rolls[0].hostOptions).toContainEqual(expect.objectContaining({ key: `effect:${effect.id}`, id: 'damage' }));

    // The host stored the first roll (BoneValorRules.deathrunSnapshot); the next damage window continues it.
    effect.deathrunRoll = { expression: '3d8', total: 12, rolls: [5, 4, 3] };
    effect.deathrunRemaining = [0, 1, 2];
    effect.counter = { value: 1, max: 100 };
    const next = await first();
    expect(next.rolls[0].deathrun).toEqual({ effectId: effect.id, count: 1 });
    expect(next.rolls[0].deathrunRemove).toBe(2);

    const result = { id: 9, ts: 90, fromId: 'me', from: 'Hero', kind: 'dice', expression: '2d8', rolls: [5, 4], total: 9, source: 'damage',
      weapon: 'Sword', deathrun: { effectId: effect.id, count: 1 } } as RollMessage;
    expect(availableRollTriggers(c, rollContext(result)!).some(t => t.key === 'card:Deathrun' && t.trigger.deathrunResult)).toBe(true);
    expect(availableRollTriggers(c, rollContext({ ...result, deathrun: undefined })!).some(t => t.trigger.deathrunResult)).toBe(false);
  });
});

/** The reuse fixture: a differently named v2 card with other parameters (two dice per target, its own label). */
describe('H1 reuse of repostRoll by another feature', () => {
  const chain: V2Automation = { rules: [{ id: 'arc', label: 'Arc to the next target',
    trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'optional' }, presentation: { noReport: true },
    steps: [{ type: 'repostRoll', where: { expr: 'die.kept' }, count: 2, prompt: 'Remove two dice', label: 'Chain Lightning arc',
      consequence: 'Arcs on with {result} damage.', as: 'left' }, { type: 'report', text: '{left} dice remain.', values: { left: { expr: 'results.left' } } }] } as Rule] };

  it('validates, picks two dice and binds how many remain', async () => {
    expect(() => loadCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards',
      entries: [{ id: 'chain', name: 'Chain Lightning', automation: chain }] })).not.toThrow();
    const c = emptyCharacter('Hero');
    const source: RuntimeSource = { key: 'chain', kind: 'card', id: 'chain', name: 'Chain Lightning', category: 'domain-cards', automation: chain };
    const ctx: RuntimeContext = { ...sheetContext(c, { sources: [source] }), interactions: { choose: async () => ['0', '2'] } };
    const m = result({ source: 'damage', expression: '4d10+3', rolls: [9, 1, 4, 6], total: 23,
      breakdown: [{ label: 'Lightning', expression: '4d10', rolls: [9, 1, 4, 6], total: 20 }, { label: 'Bonus', expression: '3', rolls: [], total: 3 }] } as Partial<RollMessage>);
    const outcome = await runRule(ctx, source, 'arc', { roll: postedRoll(c, m)!.roll });
    expect(outcome.status === 'completed' && outcome.operations).toEqual([
      { type: 'repostRoll', source: 'chain', from: 'event-roll', dice: [0, 2], label: 'Chain Lightning arc', consequence: 'Arcs on with {result} damage.' },
      { type: 'report', source: 'chain', text: '2 dice remain.' }]);
  });

  it('is refused outside the rule\'s own after-roll steps', () => {
    const invalid = (automation: unknown) => {
      try { loadCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards', entries: [{ id: 'x', name: 'X', automation }] }); }
      catch (error) { return (error as CatalogValidationError).diagnostics[0].message; }
      return 'valid';
    };
    const step = chain.rules[0].steps[0];
    const { presentation: _report, ...reported } = chain.rules[0];
    expect(invalid({ rules: [{ ...reported, trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' } }] }))
      .toBe('repostRoll requires an after-roll trigger');
    expect(invalid({ rules: [{ ...chain.rules[0], steps: [{ type: 'call', template: 't', args: {} }] }],
      templates: undefined }) ).not.toBe('valid');
    expect(invalid({ rules: [{ ...chain.rules[0], steps: [{ ...step, consequence: 'Arcs {left}' }] }] }))
      .toBe('A consequence can only contain the {result} placeholder');
    expect(invalid({ rules: [{ ...chain.rules[0], steps: [{ ...step, count: 0 }] }] })).not.toBe('valid');
  });
});
