// F3: conversion and runtime behavior of ActionDef.check and RollTrigger.advanceEffect. v1 runs both on the Online Play host
// (OnlineSessionServer: the `check` block and the `advanceEffect` block of the feature action); the expectations here restate
// that code, and the host's own tests (OnlineSessionServerTest) cover the v1 branch.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { CatalogValidationError } from './diagnostics';
import { convertV1Automation } from './convert-v1';
import type { ActorSnapshot } from './evaluate';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeContext, type RuntimeSource, type WorkflowState } from './runtime';
import type { Automation, Category, Effect, Rule } from './schema';
import { validateCatalog } from './validate';

const convert = (automation: unknown, category: Category = 'classes'): Automation => convertV1Automation(automation, category, '/automation');
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;

function reason(fn: () => unknown): string {
  try { fn(); } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics.map(item => `${item.code} ${item.path}: ${item.message}`).join('\n');
    throw error;
  }
  return '';
}

const traits = { Agility: 2, Strength: 3, Finesse: 0, Instinct: 1, Presence: 0, Knowledge: 3 };
const snapshot = (level: number, effects: ActorSnapshot['effects'] = []): ActorSnapshot => ({ id: 'hero', name: 'Hero', level, tier: 1,
  base: { proficiency: 2, spellcast: 0, traits },
  stats: { proficiency: 2, spellcast: 0, evasion: 11, armorScore: 3, majorThreshold: 8, severeThreshold: 15, traits },
  tracks: { hp: { marked: 0, max: 6 }, stress: { marked: 1, max: 6 }, armor: { marked: 1, max: 3 }, hope: { current: 4, max: 6 } }, effects });

function context(die: number, actor = snapshot(1)): RuntimeContext {
  const state: WorkflowState = { actors: { hero: structuredClone(actor) }, fear: { value: 0, max: 12 }, sources: {}, quantities: {} };
  return { actor: 'hero', character: { class: 'Guardian', subclass: '', ancestries: [], community: '' }, state, rollDie: () => die,
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false,
      loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 } };
}

function source(automation: Automation, category: Category = 'classes'): RuntimeSource {
  validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [{ id: 'src', name: 'Source', automation }] });
  return { key: 'src-1', kind: 'feature', id: 'src', name: 'Source', category, automation, inventory: false };
}

const attack = () => ({ roll: rollEventData(rollEventContext({ kind: 'action', tags: ['attack', 'action'] }), { total: 12 }) });

describe('F3 check conversion', () => {
  const action = (check: Record<string, unknown>, extra: Record<string, unknown> = {}) =>
    ({ actions: [{ id: 'use', label: 'Unshakable', check, ...extra }] });

  it('converts the unless form to a roll, a branch that marks the track and reports like v1', () => {
    expect(rule(convert(action({ dice: '1d6', unless: 6, mark: 'stress' })), 'action-use').steps).toEqual([
      { type: 'roll', dice: { count: 1, sides: 6 }, as: 'check_use' },
      { type: 'branch', condition: { expr: 'results.check_use.total != 6' },
        then: [{ type: 'change', operation: 'mark', resource: { track: 'stress' }, amount: 1 },
          { type: 'report', text: 'Marked 1 Stress.', values: {} }],
        else: [{ type: 'report', text: 'No Stress marked.', values: {} }] }]);
  });

  it('marks unconditionally when v1 has no unless (the die can never equal the missing number)', () => {
    const steps = rule(convert(action({ dice: '1d6', mark: 'hp' })), 'action-use').steps;
    expect(steps.map(step => step.type)).toEqual(['roll', 'change', 'report']);
  });

  it('runs: a 6 marks nothing, any other face marks one Stress', async () => {
    const converted = convert(action({ dice: '1d6', unless: 6, mark: 'stress' }));
    for (const [die, marked] of [[6, 1], [5, 2], [1, 2]] as const) {
      const result = await runRule(context(die), source(converted), 'action-use');
      expect(result.status).toBe('completed');
      if (result.status !== 'completed') continue;
      expect(result.state.actors.hero.tracks.stress.marked).toBe(marked);
      expect(result.reports).toEqual([die === 6 ? 'No Stress marked.' : 'Marked 1 Stress.']);
    }
  });

  it('converts the success form on a trigger: the steps run on the number, "No effect" otherwise', async () => {
    const converted = convert({ rollTriggers: [{ id: 'inv', label: 'Invigorating: roll a d4', on: 'attack', check: { dice: '1d4', success: 4 },
      steps: [{ op: 'clear', resource: 'stress', amount: 1 }] }] }, 'weapons');
    const trigger = rule(converted, 'trigger-inv');
    expect(trigger.steps.map(step => step.type)).toEqual(['roll', 'branch']);
    const win = await runRule(context(4), source(converted, 'weapons'), 'trigger-inv', attack());
    expect(win.status === 'completed' ? win.state.actors.hero.tracks.stress.marked : JSON.stringify(win)).toBe(0);
    const lose = await runRule(context(3), source(converted, 'weapons'), 'trigger-inv', attack());
    expect(lose.status === 'completed' && lose.state.actors.hero.tracks.stress.marked).toBe(1);
    expect(lose.status === 'completed' && lose.reports).toEqual(['No effect (needed 4).']);
  });

  it('converts gain to a Focus gain through a bound pool and reports "No resource gained."', async () => {
    const converted = convert({ rollTriggers: [{ id: 'inv', label: 'Invigorating', on: 'attack', requiresEffect: 'Invigorating', check: { dice: '1d4', success: 4, gain: 'focus' } }] });
    const trigger = rule(converted, 'trigger-inv');
    expect(JSON.stringify(trigger.steps)).toContain('"resource":"focus"');
    expect(rule(converted, 'pool-bindings').steps).toEqual([{ type: 'bindPool', id: 'focus', pool: 'focus', access: 'write' }]);
    expect(JSON.stringify(trigger.steps)).toContain('No resource gained.');
  });

  it.each([
    ['gain without success', action({ dice: '1d4', gain: 'focus' }), '/actions/0/check/gain'],
    ['success beside unless', action({ dice: '1d4', success: 4, unless: 2 }), '/actions/0/check/unless'],
    ['a multi-die check', action({ dice: '2d6', unless: 6 }), '/actions/0/check/dice'],
    ['a die bonus', action({ dice: '1d6+1', unless: 6 }), '/actions/0/check/dice'],
    ['a success that is no face', action({ dice: '1d4', success: 5 }), '/actions/0/check/success'],
    ['unless with steps (v1 ignores the steps)', action({ dice: '1d6', unless: 6 }, { steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }), '/actions/0/steps'],
    ['a damage v1 never rolls with a check', action({ dice: '1d6', unless: 6 }, { damage: { dice: '1d6', fixed: true } }), '/actions/0/damage'],
    ['a report v1 never reaches', action({ dice: '1d6', unless: 6 }, { report: { text: 'x' } }), '/actions/0/report'],
    ['an unknown track', action({ dice: '1d6', unless: 6, mark: 'hope' }), '/actions/0/check/mark'],
    ['an effect step (host stacking)', action({ dice: '1d4', success: 4 }, { steps: [{ op: 'effect', effect: { name: 'Fast', kind: 'buff' } }] }), '/actions/0/steps'],
    ['an unless check on a trigger (v1 never records its use)', { rollTriggers: [{ id: 'a', label: 'A', on: 'attack', check: { dice: '1d6', unless: 6 } }] }, '/rollTriggers/0/check/unless'],
  ])('rejects %s at the original path', (_name, input, path) => {
    expect(reason(() => convert(input))).toContain(path);
  });

  it('accepts and ignores check on a roll option, where v1 never reads it', () => {
    const converted = convert({ rollOptions: [{ id: 'o', label: 'O', roll: 'attack', value: 1, check: { dice: '1d6', unless: 6 } }] });
    expect(rule(converted, 'option-o').steps.map(step => step.type)).toEqual(['rollModifier']);
  });
});

describe('F3 advanceEffect conversion', () => {
  const effect = (extra: Record<string, unknown> = {}) => ({ name: 'Unstoppable', kind: 'buff', until: 'scene',
    counter: { value: 1, max: 4, maxByLevel: { '5': 6 } }, ...extra });
  const guardian = (trigger: Record<string, unknown> = {}) => ({
    actions: [{ id: 'use', label: 'Unstoppable', steps: [{ op: 'effect', effect: effect() }] }],
    rollTriggers: [{ id: 'advance', label: 'Unstoppable: advance', on: 'damage', requiresEffect: 'Unstoppable', advanceEffect: 'Unstoppable', usesSource: false, ...trigger }] });

  it('moves the trigger into the effect that owns the counter', () => {
    const converted = convert(guardian());
    expect(converted.rules.map(item => item.id)).toEqual(['action-use']);
    const applied = rule(converted, 'action-use').steps.find(step => step.type === 'applyEffect') as { effect: Effect };
    const advance = applied.effect.automation!.rules.find(item => item.id === 'trigger-advance')!;
    expect(advance.trigger).toMatchObject({ type: 'roll', phase: 'after', on: 'damage' });
    expect(advance.steps.map(step => step.type)).toEqual(['let', 'branch']);
  });

  async function advanced(level: number, value: number) {
    const converted = convert(guardian());
    const applied = rule(converted, 'action-use').steps.find(step => step.type === 'applyEffect') as { effect: Effect };
    const effectAutomation = applied.effect.automation!;
    const ctx = context(1, snapshot(level, [{ id: 'e1', key: 'Unstoppable' }]));
    const src = { ...source(effectAutomation), key: 'effect-1', kind: 'effect' as const, name: 'Unstoppable' };
    ctx.state.sources['effect-1'] = { state: { counter: value } } as never;
    const result = await runRule(ctx, src, 'trigger-advance', { roll: rollEventData(rollEventContext({ kind: 'damage', tags: ['damage'] }), { total: 7 }) });
    return result;
  }

  it('increases the counter and reports it', async () => {
    const result = await advanced(1, 2);
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(result.reports).toEqual(['Unstoppable die increased to 3 (d4).']);
    expect(result.state.sources['effect-1'].state?.counter).toBe(3);
  });

  it('ends the effect when the die would pass its maximum, which grows at level 5', async () => {
    const ended = await advanced(1, 4);
    expect(ended.status === 'completed' && ended.operations.map(operation => operation.type)).toContain('removeEffect');
    expect(ended.status === 'completed' && ended.reports).toEqual(['Ended Unstoppable (die exceeded d4).']);
    const grown = await advanced(5, 4);
    expect(grown.status === 'completed' && grown.reports).toEqual(['Unstoppable die increased to 5 (d6).']);
  });

  it('advances a die at the maximum of one tier to the next value only when the maximum allows it', async () => {
    const boundary = await advanced(1, 3);
    expect(boundary.status === 'completed' && boundary.state.sources['effect-1'].state?.counter).toBe(4);
    expect(boundary.status === 'completed' && boundary.reports).toEqual(['Unstoppable die increased to 4 (d4).']);
  });

  it.each([
    ['an effect the source does not define', { actions: [], rollTriggers: [{ id: 'a', label: 'A', on: 'damage', advanceEffect: 'Missing' }] }, '/rollTriggers/0/advanceEffect'],
    ['an effect without a counter', { actions: [{ id: 'u', label: 'U', steps: [{ op: 'effect', effect: { name: 'Plain', kind: 'buff' } }] }],
      rollTriggers: [{ id: 'a', label: 'A', on: 'damage', advanceEffect: 'Plain' }] }, '/rollTriggers/0/advanceEffect'],
  ])('rejects %s', (_name, input, path) => {
    expect(reason(() => convert(input))).toContain(path);
  });

  it.each([
    ['a use limit of the trigger', { uses: { max: 1, per: 'rest' } }, '/rollTriggers/0/uses'],
    ['a check beside the advance', { check: { dice: '1d4', success: 4 } }, '/rollTriggers/0/check'],
  ])('rejects %s', (_name, extra, path) => {
    expect(reason(() => convert(guardian(extra)))).toContain(path);
  });

  it('rejects a trigger that would charge the source use limit from inside the effect', () => {
    expect(reason(() => convert({ ...guardian({ usesSource: true }), uses: { max: 1, per: 'longRest' } }))).toContain('v1-effect-uses');
    expect(reason(() => convert({ ...guardian(), uses: { max: 1, per: 'longRest' } }))).toBe('');
  });

  it('rejects an effect name that two definitions share', () => {
    const twice = guardian();
    twice.actions.push({ id: 'again', label: 'Again', steps: [{ op: 'effect', effect: effect() }] });
    expect(reason(() => convert(twice))).toContain('defined more than once');
  });
});

describe('F3 maintained entries', () => {
  const directory = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));
  const entries = (file: string): Array<{ id: string; automation?: unknown; features?: Array<{ name: string; automation?: unknown }> }> =>
    JSON.parse(readFileSync(`${directory}${file}`, 'utf8')).entries;

  it('converts the check of the Invigorating weapons and Unshakable without changing their data', () => {
    for (const id of ['scepter-of-elias', 'enchanted-lute']) {
      const weapon = entries('weapons.json').find(item => item.id === id)!;
      expect(rule(convert(weapon.automation, 'weapons'), 'trigger-invigorating').steps.map(step => step.type)).toEqual(['roll', 'branch']);
    }
    const unshakable = entries('ancestries.json').find(item => item.id === 'firbolg')!.features!.find(item => item.name === 'Unshakable')!;
    expect(rule(convert(unshakable.automation, 'ancestries'), 'action-use').steps.map(step => step.type)).toEqual(['roll', 'branch']);
  });

  it('moves the Guardian advance trigger into Unstoppable, except for the mitigation another task owns', () => {
    const guardian = entries('classes.json').find(item => JSON.stringify(item).includes('advanceEffect'))!;
    const feature = guardian.features!.find(item => JSON.stringify(item.automation).includes('advanceEffect'))!;
    const message = reason(() => convert(feature.automation));
    expect(message).toContain('mitigation');
    expect(message).not.toContain('advanceEffect');
  });
});
