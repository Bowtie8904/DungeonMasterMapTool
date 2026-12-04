// Witch and linked sources on primitives (no handler), read from the maintained catalog (Candescent Robes' rule without its texts
// from the frozen fixture test-support/fixtures/automation/witch-linked-sources.json):
// - Last Light Engine: a host-applied watch rule with the trigger `given` and a literal `change`;
// - Vital Ward, Conjured Steeds: `Effect.requiresSourceEffect`, tied by the host to the inviting character's effect instance it
//   recorded on the invitation;
// - Conjured Steeds: an expression-valued `invite.maxClaims` evaluated when the inviting run completes;
// - Lunar Phases (Moon mastery): `roll`/`let` + `branch` per face + `applyEffect`, reading the held phase through the
//   `effectState(key, state)` expression.
// The host halves are K9HostTest and OnlineSessionServerTest.
import { describe, expect, it } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { effectStateOf, sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { isHostWatch, watchRuns } from '../daggerheart/automation/lifecycle';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Rule, Step } from './schema';
import FIXTURES from '../test-support/fixtures/automation/witch-linked-sources.json';

type Entry = { id: string; name: string; features?: Array<{ name: string; text?: string; automation?: Automation }>;
  automation?: Automation; domain?: string; level?: number; cardType?: string; recall?: number; text?: string };
const entry = (file: string, id: string): Entry => liveCatalog<{ entries: Entry[] }>(file).entries.find(item => item.id === id)!;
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
  const ctx = { ...sheetContext(c, { sources }), rollDie: () => faces.shift() ?? 1, createId: () => `k9-effect-${ids++}`,
    interactions: { requestAmount: () => answers.amount ?? 1 } };
  const result = await runRule(ctx as never, source(c, ruleId), ruleId);
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  return result;
}

describe('Last Light Engine: a host-applied watch rule', () => {
  const robes = () => structuredClone(FIXTURES['Candescent Robes']) as Automation;

  it('clears the Armor Slots on the Hope drop to 0 while the same armor stays equipped', () => {
    const automation = robes();
    expect(automation.rules).toEqual([{ id: 'zero-hope-clear-armor',
      trigger: { type: 'watch', condition: { expr: 'actor.tracks.hope.current == 0' }, edge: 'enter', given: { expr: 'equipped("armor", source.id)' } },
      steps: [{ type: 'change', resource: { track: 'armor' }, operation: 'clear', amount: 1 }] }]);
    // The host applies it on every saved Hope drop (a host-made change too); the browser producer runs none of it.
    expect(isHostWatch(automation.rules[0])).toBe(true);
    const c = bare();
    c.activeArmor = { ...c.activeArmor!, name: 'Candescent Robes', automation: automation as never, catalog: { id: 'candescent-robes', category: 'armor' } as never };
    syncAutomationState(c);
    const spent = structuredClone(c);
    spent.hope.on = 0;
    expect(watchRuns(c, spent).runs).toEqual([]);
  });
});

describe('requiresSourceEffect and an amount-dependent claim limit', () => {
  it('Vital Ward: the claimed ward requires the caster\'s Vital Ward, which the host ties to the cast it recorded', () => {
    const automation = entry('domain-cards', 'vital-ward').automation!;
    for (const kind of ['physical', 'magic']) {
      const claim = rule(automation, `action-${kind}-claim-enter`);
      const apply = claim.steps.find((step): step is Extract<Step, { type: 'applyEffect' }> => step.type === 'applyEffect')!;
      expect(apply.effect).toMatchObject({ key: 'Vital Ward benefits', requiresSourceEffect: 'Vital Ward' });
      expect(rule(automation, `action-${kind}`).invite).toEqual({ rules: [`action-${kind}-claim-enter`] });
    }
  });

  it('Conjured Steeds: one claim per Hope beyond the first (max(0, amount - 1)), the caster excluded', async () => {
    const automation = entry('domain-cards', 'conjured-steeds').automation!;
    const conjure = rule(automation, 'action-conjure');
    expect(conjure.invite).toEqual({ rules: ['action-conjure-claim-ride'], allowSourceOwner: true,
      maxClaims: { expr: 'max(0, results.amount - 1)' }, excludeSourceActor: true });
    const ride = rule(automation, 'action-conjure-claim-ride').steps.find((step): step is Extract<Step, { type: 'applyEffect' }> => step.type === 'applyEffect')!;
    expect(ride.effect).toMatchObject({ key: 'Conjured Steed', requiresSourceEffect: 'Conjured Steed' });
    const e = entry('domain-cards', 'conjured-steeds');
    for (const amount of [1, 2, 3]) {
      const c = bare();
      c.loadout.push({ name: e.name, domain: e.domain!, level: e.level!, type: 'Spell', recall: e.recall!, text: e.text ?? '', automation: automation as never } as never);
      syncAutomationState(c);
      const result = await run(c, 'action-conjure', { amount });
      expect(result.inviteMaxClaims).toBe(Math.max(0, amount - 1));
      expect(result.state.actors[Object.keys(result.state.actors)[0]].tracks.hope.current).toBe(3 - amount);
    }
  });
});

describe('Lunar Phases', () => {
  const moon = () => entry('classes', 'witch-moon-mastery').features!.find(feature => feature.name === 'Lunar Phases')!;
  const v2Sheet = () => {
    const c = bare();
    c.features.push({ name: 'Lunar Phases', text: '', source: 'Witch: Moon', automation: moon().automation as never });
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  };
  // The phase texts per face and the line `Lunar Phases: rolled|increased to <face>. <text>`.
  const PHASES = ['Spend a Hope to negate Minor damage.', '+2 to damage rolls.', '+2 to damage rolls.', '+3 to Major and Severe damage thresholds.',
    '+1 to Evasion.', '+1 to Evasion.'];
  const phaseText = (face: number) => PHASES[face - 1];

  it.each([1, 2, 3, 4, 5, 6])('rolls face %i and applies the phase, counter and line', async face => {
    const result = await run(v2Sheet(), 'action-roll', { faces: [face] });
    const applied = result.operations.filter(op => op.type === 'applyEffect') as unknown as { effect: Record<string, unknown> }[];
    expect(applied).toHaveLength(1);
    expect(applied[0].effect).toMatchObject({ key: 'Lunar Phases', name: 'Lunar Phases', group: 'lunar-phases', duration: 'session', text: phaseText(face) });
    const counter = JSON.stringify(applied[0].effect.automation);
    expect(counter).toContain(`{"type":"state","id":"counter","valueType":"number","initial":${face},"max":6}`);
    expect(result.reports).toEqual([`Lunar Phases: rolled ${face}. ${phaseText(face)}`]);
  });

  it('advances the held phase (a 6 becomes a 1)', async () => {
    for (const previous of [1, 3, 6]) {
      const next = previous % 6 + 1;
      const rolled = await run(v2Sheet(), 'action-roll', { faces: [previous] });
      const { duration, ...held } = (rolled.operations.find(op => op.type === 'applyEffect') as unknown as { effect: Record<string, unknown> }).effect;
      const c = v2Sheet();
      c.effects.push({ ...held, id: 'moon', until: duration, params: {} } as never);
      expect(syncAutomationState(c)).toBeUndefined();
      expect(effectStateOf(c, 'Lunar Phases', 'counter')).toBe(previous);
      const result = await run(c, 'action-advance');
      expect(result.reports.at(-1)).toBe(`Lunar Phases: increased to ${next}. ${phaseText(next)}`);
      expect(JSON.stringify(result.operations)).toContain(`"initial":${next}`);
    }
  });

  it('reads the counter of a held v2 phase (its saved state, else its initial value)', () => {
    const c = v2Sheet();
    c.effects.push({ id: 'moon', key: 'Lunar Phases', name: 'Lunar Phases', kind: 'buff', until: 'session',
      automation: { rules: [{ id: 'effect-counter', trigger: { type: 'passive' }, steps: [{ type: 'state', id: 'counter', valueType: 'number', initial: 2, max: 6 }] }] } } as never);
    expect(effectStateOf(c, 'Lunar Phases', 'counter')).toBe(2);
    c.automationState = { version: 1, sources: { 'effect:moon': { source: { kind: 'effect', name: 'Lunar Phases' }, state: { counter: 5 } } } } as never;
    expect(effectStateOf(c, 'Lunar Phases', 'counter')).toBe(5);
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
    if (result.status === 'failed') expect(result.diagnostics[0].message).toBe('Roll your Lunar Phases die first');
  });
});
