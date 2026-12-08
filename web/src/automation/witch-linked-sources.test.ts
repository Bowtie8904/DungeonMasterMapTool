// Linked sources on primitives (no handler), read from the test catalogs:
// - a host-applied watch rule with the trigger `given` and a literal `change` (Test Armor Given Watch, modelled on Last Light Engine);
// - `Effect.requiresSourceEffect`, tied by the host to the inviting character's effect instance it recorded on the invitation, and an
//   expression-valued `invite.maxClaims` evaluated when the inviting run completes (Test Required Effect Claim Card, modelled on
//   Vital Ward and Conjured Steeds);
// - `roll`/`let` + `branch` per face + `applyEffect`, reading the held phase through the `effectState(key, state)` expression (Test
//   Phase Die Card, modelled on the Moon mastery's Lunar Phases).
// The host halves are K9HostTest and OnlineSessionServerTest.
import { describe, expect, it } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { effectStateOf, sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { isHostWatch, watchRuns } from '../daggerheart/automation/lifecycle';
import { runRule, type RuntimeSource, dieByDie } from './runtime';
import type { Automation, Rule, Step } from './schema';

type Entry = { id: string; name: string; features?: Array<{ name: string; text?: string; automation?: Automation }>;
  automation?: Automation; domain?: string; level?: number; cardType?: string; recall?: number; text?: string };
const entry = (file: string, id: string): Entry => testEntry<Entry>(file, id);
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;

function bare(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = [];
  c.resources = {}; c.hope.on = 3; c.hope.slots = 6;
  return c;
}

function source(c: CharacterSheet, ruleId: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => item.automation.rules.some(found => found.id === ruleId))!;
}

async function run(c: CharacterSheet, ruleId: string, answers: { faces?: number[]; amount?: number } = {}) {
  const faces = [...answers.faces ?? []];
  const sources = sheetSources(c).sources;
  let ids = 0;
  const ctx = { ...sheetContext(c, { sources }), rollDice: dieByDie(() => faces.shift() ?? 1), createId: () => `k9-effect-${ids++}`,
    interactions: { requestAmount: () => answers.amount ?? 1 } };
  const result = await runRule(ctx as never, source(c, ruleId), ruleId);
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  return result;
}

describe('a host-applied watch rule with a `given` condition', () => {
  const armor = () => entry('armor', 'test-armor-given-watch');

  it('is applied by the host on every saved change that enters its condition, never by the browser producer', () => {
    const { name, automation } = armor();
    expect(automation!.rules[0].trigger).toMatchObject({ type: 'watch', edge: 'enter', given: { expr: expect.any(String) } });
    // The host applies it on every saved Hope drop (a host-made change too); the browser producer runs none of it.
    expect(isHostWatch(automation!.rules[0])).toBe(true);
    const c = bare();
    c.activeArmor = { ...c.activeArmor!, name, automation: automation as never, catalog: { id: armor().id, category: 'armor' } as never };
    syncAutomationState(c);
    const spent = structuredClone(c);
    spent.hope.on = 0;
    expect(watchRuns(c, spent).runs).toEqual([]);
  });
});

describe('requiresSourceEffect and an amount-dependent claim limit', () => {
  it('one claim per Hope beyond the first (max(0, amount - 1)), the caster excluded, each claim requiring the caster\'s effect', async () => {
    const e = entry('domain-cards', 'test-required-effect-claim-card');
    const automation = e.automation!;
    const share = rule(automation, 'action-share');
    const applies = (found: Rule) => found.steps.find((step): step is Extract<Step, { type: 'applyEffect' }> => step.type === 'applyEffect')!;
    const claim = applies(rule(automation, share.invite!.rules[0]));
    // The claimed effect requires the effect the inviting run applies to the caster.
    expect(claim.effect.requiresSourceEffect).toBe(applies(share).effect.key);
    expect(share.invite).toMatchObject({ allowSourceOwner: true, excludeSourceActor: true, maxClaims: { expr: expect.any(String) } });
    for (const amount of [1, 2, 3]) {
      const c = bare();
      c.loadout.push({ name: e.name, domain: e.domain!, level: e.level!, type: 'Spell', recall: e.recall!, text: e.text ?? '', automation: automation as never } as never);
      syncAutomationState(c);
      const result = await run(c, 'action-share', { amount });
      expect(result.inviteMaxClaims).toBe(Math.max(0, amount - 1));
      expect(result.state.actors[Object.keys(result.state.actors)[0]].tracks.hope.current).toBe(3 - amount);
    }
  });
});

describe('a phase die (effectState)', () => {
  const card = () => entry('domain-cards', 'test-phase-die-card');
  const roll = () => rule(card().automation!, 'action-roll');
  /** The die's sides, and the effect each face's branch applies with its report line. */
  const SIDES = (roll().steps.find(step => step.type === 'roll') as { dice: { sides: number } }).dice.sides;
  const branches = (id: string) => rule(card().automation!, id).steps.filter((step): step is Extract<Step, { type: 'branch' }> => step.type === 'branch');
  const phase = (id: string, face: number) => {
    const then = branches(id)[face - 1].then;
    return { effect: (then.find(step => step.type === 'applyEffect') as Extract<Step, { type: 'applyEffect' }>).effect,
      line: (then.find(step => step.type === 'report') as { text: string }).text };
  };
  const KEY = phase('action-roll', 1).effect.key;
  const FACES = Array.from({ length: SIDES }, (_, i) => i + 1);
  const v2Sheet = () => {
    const c = bare();
    c.features.push({ name: card().name, text: '', source: 'Test', automation: card().automation as never });
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  };

  it.each(FACES)('rolls face %i and applies the phase, counter and line', async face => {
    const result = await run(v2Sheet(), 'action-roll', { faces: [face] });
    const applied = result.operations.filter(op => op.type === 'applyEffect') as unknown as { effect: Record<string, unknown> }[];
    expect(applied).toHaveLength(1);
    const declared = phase('action-roll', face);
    expect(applied[0].effect).toMatchObject({ key: KEY, group: declared.effect.group, duration: declared.effect.duration, text: declared.effect.text });
    const counter = JSON.stringify(applied[0].effect.automation);
    expect(counter).toContain(`{"type":"state","id":"counter","valueType":"number","initial":${face},"max":${SIDES}}`);
    expect(result.reports).toEqual([declared.line]);
  });

  it('advances the held phase (the last face becomes the first)', async () => {
    for (const previous of [1, SIDES - 1, SIDES]) {
      const next = previous % SIDES + 1;
      const rolled = await run(v2Sheet(), 'action-roll', { faces: [previous] });
      const { duration, ...held } = (rolled.operations.find(op => op.type === 'applyEffect') as unknown as { effect: Record<string, unknown> }).effect;
      const c = v2Sheet();
      c.effects.push({ ...held, id: 'moon', until: duration, params: {} } as never);
      expect(syncAutomationState(c)).toBeUndefined();
      expect(effectStateOf(c, KEY, 'counter')).toBe(previous);
      const result = await run(c, 'action-advance');
      expect(result.reports.at(-1)).toBe(phase('action-advance', next).line);
      expect(JSON.stringify(result.operations)).toContain(`"initial":${next}`);
    }
  });

  it('reads the counter of a held v2 phase (its saved state, else its initial value)', () => {
    const c = v2Sheet();
    c.effects.push({ id: 'moon', key: KEY, name: KEY, kind: 'buff', until: 'session',
      automation: { rules: [{ id: 'effect-counter', trigger: { type: 'passive' }, steps: [{ type: 'state', id: 'counter', valueType: 'number', initial: 2, max: 6 }] }] } } as never);
    expect(effectStateOf(c, KEY, 'counter')).toBe(2);
    c.automationState = { version: 1, sources: { 'effect:moon': { source: { kind: 'effect', name: KEY }, state: { counter: 5 } } } } as never;
    expect(effectStateOf(c, KEY, 'counter')).toBe(5);
    expect(effectStateOf(c, 'Sun', 'counter')).toBeUndefined();
  });

  it('reads the state of an effect applied earlier in the same run', async () => {
    const c = bare();
    const state = (initial: number) => ({ type: 'state', id: 'counter', valueType: 'number', initial });
    c.features.push({ name: 'Probe', text: '', source: 'Test', automation: { rules: [{ id: 'probe', label: 'Probe', trigger: { type: 'action' }, steps: [
      { type: 'applyEffect', effect: { key: 'Moon', name: 'Moon', kind: 'buff', duration: 'session', stacking: 'replaceKey',
        automation: { rules: [{ id: 'counter', trigger: { type: 'passive' }, steps: [{ ...state(5) }] }] } } },
      { type: 'require', when: { expr: 'hasEffect("Moon")' }, unavailable: 'No effect' },
      { type: 'let', value: { expr: 'coalesce(effectState("Moon", "counter"), 0)' }, as: 'face' },
      { type: 'let', value: { expr: 'present(effectState("Moon", "phase"))' }, as: 'other' }],
      texts: { button: 'Probe', reportTitle: 'Test - Probe' } }] } as never });
    expect(syncAutomationState(c)).toBeUndefined();
    const result = await run(c, 'probe');
    expect(result.results).toMatchObject({ face: 5, other: false });
  });

  it('refuses the advance without a held phase', async () => {
    const c = v2Sheet();
    const sources = sheetSources(c).sources;
    const result = await runRule(sheetContext(c, { sources }), source(c, 'action-advance'), 'action-advance');
    expect(result.status).toBe('failed');
    const required = rule(card().automation!, 'action-advance').steps.find(step => step.type === 'require') as { unavailable: string };
    if (result.status === 'failed') expect(result.diagnostics[0].message).toBe(required.unavailable);
  });
});
