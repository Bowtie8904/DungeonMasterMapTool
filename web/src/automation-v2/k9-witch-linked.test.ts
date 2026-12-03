// Task K9: the Witch and linked leftovers that the agreed primitives plus four reusable extensions express (no handler):
// - `zeroHopeClearArmor` (Last Light Engine): a host-applied watch rule with the new trigger `given` and a literal `change`;
// - `requiresSourceEffect` (Vital Ward, Conjured Steeds): `Effect.requiresSourceEffect`, tied by the host to the inviting character's
//   effect instance it recorded on the invitation (v1 `activationId`);
// - `benefitsPerAmount` (Conjured Steeds): an expression-valued `invite.maxClaims` evaluated when the inviting run completes;
// - `lunarPhases` + `witchAction` lunarRoll/lunarAdvance (Moon mastery): `roll`/`let` + `branch` per face + `applyEffect`, reading the
//   held phase through the new `effectState(key, state)` expression.
// v1 is the browser engine (`runActionDetailed` for the lunar actions) and the host (`ArmorFeatureRules`, `ArcanaSageRules`,
// `attachActionBenefits`); the host halves are K9HostTest and OnlineSessionServerTest.
import { describe, expect, it } from 'vitest';
import { v1Catalog } from '../catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { runActionDetailed, type ActionDef, type Automation as V1Automation } from '../daggerheart/engine';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { effectStateOf, sheetContext, sheetSources } from './dispatch';
import { isHostWatch, watchRuns } from './lifecycle';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Category, Rule, Step } from './schema';

type Entry = { id: string; name: string; features?: Array<{ name: string; text?: string; automation?: V1Automation }>;
  automation?: V1Automation; domain?: string; level?: number; cardType?: string; recall?: number; text?: string };
const entry = (file: string, id: string): Entry => v1Catalog<{ entries: Entry[] }>(file).entries.find(item => item.id === id)!;
const convert = (automation: unknown, category: Category): Automation => convertV1Automation(structuredClone(automation), category, '/automation');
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

describe('K9 Last Light Engine (zeroHopeClearArmor) -> a host-applied watch rule', () => {
  const robes = () => convert(entry('armor', 'candescent-robes').automation, 'armor');

  it('clears the Armor Slots on the Hope drop to 0 while the same armor stays equipped (v1 sameArmor)', () => {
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

  it('keeps 0 as no rule and other categories rejected, as v1 reads it only from the equipped armor', () => {
    expect(convert({ zeroHopeClearArmor: 0 }, 'armor').rules).toEqual([]);
    expect(() => convert({ zeroHopeClearArmor: 1 }, 'weapons')).toThrow(CatalogValidationError);
  });
});

describe('K9 requiresSourceEffect and benefitsPerAmount', () => {
  it('Vital Ward: the claimed ward requires the caster\'s Vital Ward, which the host ties to the cast it recorded', () => {
    const automation = convert(entry('domain-cards', 'vital-ward').automation, 'domain-cards');
    for (const kind of ['physical', 'magic']) {
      const claim = rule(automation, `action-${kind}-claim-enter`);
      const apply = claim.steps.find((step): step is Extract<Step, { type: 'applyEffect' }> => step.type === 'applyEffect')!;
      expect(apply.effect).toMatchObject({ key: 'Vital Ward benefits', requiresSourceEffect: 'Vital Ward' });
      expect(rule(automation, `action-${kind}`).invite).toEqual({ rules: [`action-${kind}-claim-enter`] });
    }
  });

  it('Conjured Steeds: one claim per Hope beyond the first (v1 chatBenefitLimit max(0, amount - 1)), the caster excluded', async () => {
    const automation = convert(entry('domain-cards', 'conjured-steeds').automation, 'domain-cards');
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
      // v1 ArcanaSageRules.selectAmount: chatBenefitLimit = max(0, amount - 1).
      expect(result.inviteMaxClaims).toBe(Math.max(0, amount - 1));
      expect(result.state.actors[Object.keys(result.state.actors)[0]].tracks.hope.current).toBe(3 - amount);
    }
  });

  it('rejects requiresSourceEffect outside a chat benefit and benefitsPerAmount without a host-owned amount', () => {
    expect(() => convert({ actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect', effect: { name: 'X', kind: 'buff', requiresSourceEffect: 'Y' } }] }] }, 'domain-cards'))
      .toThrow(/requiresSourceEffect/);
    expect(() => convert({ actions: [{ id: 'a', label: 'A', benefitsPerAmount: true, chatBenefits: [{ id: 'b', label: 'B' }] }] }, 'domain-cards'))
      .toThrow(/benefitsPerAmount/);
  });
});

describe('K9 Lunar Phases (lunarPhases, witchAction lunarRoll/lunarAdvance)', () => {
  const moon = () => entry('classes', 'witch-moon-mastery').features!.find(feature => feature.name === 'Lunar Phases')!;
  const v2Sheet = () => {
    const c = bare();
    c.features.push({ name: 'Lunar Phases', text: '', source: 'Witch: Moon', automation: convert(moon().automation, 'classes') as never });
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  };
  const v1Sheet = () => {
    const c = bare();
    c.features.push({ name: 'Lunar Phases', text: '', source: 'Witch: Moon', automation: structuredClone(moon().automation) as never });
    return c;
  };
  const action = (id: string) => moon().automation!.actions!.find(item => item.id === id) as ActionDef;

  it.each([1, 2, 3, 4, 5, 6])('rolls face %i and applies v1\'s phase, counter and line', async face => {
    const v1 = v1Sheet();
    const lines = runActionDetailed(v1, 'feat:Lunar Phases', v1.features[0].automation as V1Automation, action('roll'), 'Roll Lunar Phases d6', () => face)!;
    const held = v1.effects.at(-1)!;
    const result = await run(v2Sheet(), 'action-roll', { faces: [face] });
    const applied = result.operations.filter(op => op.type === 'applyEffect') as unknown as { effect: Record<string, unknown> }[];
    expect(applied).toHaveLength(1);
    expect(applied[0].effect).toMatchObject({ key: held.name, name: held.name, group: held.group, duration: held.until, text: held.text });
    const counter = JSON.stringify(applied[0].effect.automation);
    expect(counter).toContain(`{"type":"state","id":"counter","valueType":"number","initial":${held.counter!.value},"max":6}`);
    expect(result.reports.at(-1)).toBe(lines.at(-1));
    expect(result.reports[0]).toBe(lines[0]);
  });

  it('advances the held phase (a 6 becomes a 1) as v1 does, from a v1 or a v2 held effect', async () => {
    for (const previous of [1, 3, 6]) {
      const v1 = v1Sheet();
      runActionDetailed(v1, 'feat:Lunar Phases', v1.features[0].automation as V1Automation, action('roll'), 'Roll', () => previous);
      const lines = runActionDetailed(v1, 'feat:Lunar Phases', v1.features[0].automation as V1Automation, action('advance'), 'Increase lunar die')!;
      const next = v1.effects.at(-1)!.counter!.value;
      // A v2 sheet holding the v1 effect (a mixed sheet before the migration): effectState reads its counter.
      const mixed = v2Sheet();
      mixed.effects = structuredClone(v1Sheet().effects);
      runActionDetailed(mixed, 'feat:Lunar Phases', v1Sheet().features[0].automation as V1Automation, action('roll'), 'Roll', () => previous);
      expect(effectStateOf(mixed, 'Lunar Phases', 'counter')).toBe(previous);
      syncAutomationState(mixed);
      const result = await run(mixed, 'action-advance');
      expect(result.reports.at(-1)).toBe(lines.at(-1));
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
      { type: 'let', value: { expr: 'present(effectState("Moon", "phase"))' }, as: 'other' }] }] } as never });
    expect(syncAutomationState(c)).toBeUndefined();
    const result = await run(c, 'probe');
    expect(result.results).toMatchObject({ face: 5, other: false });
  });

  it('refuses the advance without a held phase, as v1 (actionBlocker)', async () => {
    const c = v2Sheet();
    const sources = sheetSources(c).sources;
    const result = await runRule(sheetContext(c, { sources }), source(c, 'action-advance'), 'action-advance');
    expect(result.status).toBe('failed');
    if (result.status === 'failed') expect(result.diagnostics[0].message).toBe('Roll your Lunar Phases die first');
  });
});
