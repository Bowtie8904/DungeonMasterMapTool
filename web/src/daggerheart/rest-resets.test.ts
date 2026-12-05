import { describe, expect, it } from 'vitest';
import { sheetSources } from './automation/dispatch';
import type { Automation as V2Automation, Effect, Rule } from '../automation/schema';
import { AUTOMATION_STATE_VERSION, readAutomationState, resetAutomationCounters, resetPeriods, syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { applyRest, syncDerived } from './engine';
import { testEntry } from '../test-support/test-catalogs';
import { type CounterState } from '../automation/state';

// Automation use counters and resource resets: a rest refreshes rest, shortRest and scene limits (a long rest also longRest ones) and
// resets resources by their declared reset and loss; the host's scene end refreshes scene limits and its new session scene and
// session ones. The sheet holds test catalog sources (Test Reward Pool, Test Tide, Test Rest Refill Card and Test Pool Card), each
// with a spent counter of one period, and pools holding values: the sheet the host tests build in PeriodResetSheets
// (OnlineServerRestAndDowntimeTest.sceneEndAndNewSessionResetTheLimitsAndPoolsOfTheirPeriods, HostPeriodResetsTest), so both sides
// check the same resets on the same sources.

type Entry = { name: string; automation?: unknown; features?: Entry[] };
const REWARD = testEntry<Entry>('classes', 'test-session-class-pool-path-foundation').features![0];
const TIDE = testEntry<Entry>('communities', 'test-tide-community').features![0];
const REFILL = testEntry<Entry>('domain-cards', 'test-rest-refill-card');
const POOL = testEntry<Entry>('domain-cards', 'test-pool-card');

/** The reward dice and tide tokens reset at a new session, the two refill pools at a long rest, the test pool never. */
const POOLS = { 'test-reward-dice': 4, 'test-tide': 3, 'test-refill-floor': 0, 'test-refill-presence': 0, 'test-pool': 2 };
/** The Presence trait's modifier: the refill pool resets to it at a long rest. */
const PRESENCE = 2;
/** The pools after a long rest: max(1, the Knowledge total) and the Presence total. */
const LONG_REST_POOLS = { ...POOLS, 'test-refill-floor': 1, 'test-refill-presence': PRESENCE };
const PERIODS = ['longRest', 'scene', 'session', 'rest', 'shortRest'] as const;

/** The sheet with a spent counter of every period on its sources and one spent legacy `usage` entry per period. */
function restingSheet(): CharacterSheet {
  const c = emptyCharacter('Rester');
  c.mancer = { done: true };
  c.level = 5;
  c.hope = { slots: 6, total: 6, on: 3 };
  c.proficiency = { slots: 6, total: 6, on: 4 };
  c.traits = c.traits.map(trait => ({ ...trait, mod: trait.name === 'Presence' ? PRESENCE : 0 }));
  const row = (entry: Entry, instanceId: string) => ({ name: entry.name, text: '', automation: entry.automation, instanceId });
  c.features = [{ source: 'Test', ...row(REWARD, 'feat-1') } as CharacterSheet['features'][number]];
  c.heritage = [{ source: 'Test', ...row(TIDE, 'heritage-2') } as CharacterSheet['heritage'][number]];
  c.loadout = [REFILL, POOL].map((entry, i) => ({ domain: 'Codex', level: 1, recall: 1, type: 'Ability', ...row(entry, `card-${i + 3}`) }) as CharacterSheet['loadout'][number]);
  c.resources = { ...POOLS };
  const record = (kind: string, entry: Entry, counters: Record<string, CounterState>) => ({ source: { kind, name: entry.name }, counters });
  c.automationState = { version: AUTOMATION_STATE_VERSION, sources: {
    'feat-1': record('feature', REWARD, { source: { used: 1, per: 'longRest' }, 'option-reward-attack': { used: 1, per: 'shortRest' } }),
    'heritage-2': record('heritage', TIDE, { source: { used: 1, per: 'scene' } }),
    'card-3': record('card', REFILL, { source: { used: 1, per: 'session' } }),
    'card-4': record('card', POOL, { source: { used: 1, per: 'rest' } }),
  } } as CharacterSheet['automationState'];
  c.usage = Object.fromEntries(PERIODS.map(per => [`feat:Test ${per} limit`, { used: 1, per }]));
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Automation counters of the sheet: source name, counter ID and the use count of every spent one. */
function spentCounters(c: CharacterSheet): string[] {
  const state = readAutomationState(c);
  return Object.values(state?.sources ?? {})
    .flatMap(record => Object.entries(record.counters ?? {}).filter(([, counter]) => counter.used > 0)
      .map(([id, counter]) => `${record.source.name}#${id}:${counter.used}/${counter.per}`)).sort();
}

const pools = (c: CharacterSheet) => Object.fromEntries(Object.keys(POOLS).map(key => [key, c.resources?.[key]]));

type Rest = 'shortRest' | 'longRest';

function apply(c: CharacterSheet, event: Rest): void {
  applyRest(c, event === 'longRest' ? 'long' : 'short');
  expect(syncAutomationState(c)).toBeUndefined();
  syncDerived(c);
}

type HostEvent = 'scene' | 'session';

/** The spent counters of `c` whose period is not refreshed by `periods`. */
const kept = (c: CharacterSheet, periods: string[]) => spentCounters(c).filter(entry => !periods.some(per => entry.endsWith(`/${per}`)));
const REFRESHED: Record<Rest | HostEvent, string[]> = {
  shortRest: ['rest', 'shortRest', 'scene'], longRest: ['rest', 'shortRest', 'longRest', 'scene'], scene: ['scene'], session: ['scene', 'session'],
};
/** The usage entries of `c` whose period is not refreshed by `periods`. */
const keptUsage = (c: CharacterSheet, periods: string[]) => Object.fromEntries(Object.entries(c.usage).filter(([, use]) => !periods.includes(use.per)));

describe('v2 limits and resources reset by their periods', () => {
  const v2 = restingSheet();

  it('holds valid v2 sources with spent counters of every period and pools with values', () => {
    expect(sheetSources(v2).problems).toEqual([]);
    const spent = spentCounters(v2);
    for (const per of PERIODS)
      expect(spent.some(entry => entry.endsWith(`/${per}`)), `${per} in ${spent.join(', ')}`).toBe(true);
    expect(pools(v2)).toEqual(POOLS);
  });

  for (const sequence of [['shortRest'], ['longRest'], ['shortRest', 'longRest']] as Rest[][])
    it(`refreshes exactly the limits of the refreshed periods after ${sequence.join(', ')}`, () => {
      const c = structuredClone(v2);
      for (const event of sequence) {
        const before = structuredClone(c);
        apply(c, event);
        expect(spentCounters(c), event).toEqual(kept(before, REFRESHED[event]));
        expect(c.usage, event).toEqual(keptUsage(before, REFRESHED[event]));
        // A rest never resets the session pools nor the pool without a reset; a long rest refills the long-rest pools.
        expect(pools(c), event).toEqual(event === 'longRest' ? LONG_REST_POOLS : pools(before));
      }
      // Something was refreshed and something kept, so the comparison is not vacuous.
      expect(spentCounters(c).length).toBeLessThan(spentCounters(v2).length);
      expect(spentCounters(c).length).toBeGreaterThan(0);
    });

  it('recovers a sheet saved by a rest taken before this fix: the next rest refreshes its spent counters', () => {
    // The broken state: the saved usage was cleared by a rest, but the automation counters stayed spent.
    const saved = structuredClone(v2);
    for (const key of Object.keys(saved.usage)) if (saved.usage[key].per !== 'session') delete saved.usage[key];
    expect(syncAutomationState(saved)).toBeUndefined();
    expect(spentCounters(saved).filter(entry => /\/(rest|shortRest|longRest|scene)$/.test(entry)).length).toBeGreaterThan(0);
    apply(saved, 'longRest');
    expect(spentCounters(saved).every(entry => entry.endsWith('/session'))).toBe(true);
    expect(spentCounters(saved).length).toBeGreaterThan(0);
  });

  it('leaves invalid saved state unchanged', () => {
    const c = structuredClone(v2);
    (c.automationState as unknown as { version: number }).version = 99;
    const before = JSON.stringify(c.automationState);
    expect(resetAutomationCounters(c, resetPeriods('longRest'))).toBe(0);
    expect(JSON.stringify(c.automationState)).toBe(before);
  });

  // The host's scene end and new session reset the same sheet (OnlineServerRestAndDowntimeTest): the browser's counter rule
  // leaves the counters the host leaves, and a rest afterwards refreshes the rest's periods too.
  for (const event of ['scene', 'session'] as const)
    it(`refreshes after the host's ${event} exactly the refreshed periods, then rests alike`, () => {
      const c = structuredClone(v2);
      expect(resetAutomationCounters(c, resetPeriods(event))).toBeGreaterThan(0);
      c.usage = keptUsage(v2, REFRESHED[event]);
      expect(syncAutomationState(c)).toBeUndefined();
      expect(spentCounters(c)).toEqual(kept(v2, REFRESHED[event]));
      expect(spentCounters(c).length).toBeLessThan(spentCounters(v2).length);
      apply(c, 'longRest');
      expect(spentCounters(c)).toEqual(kept(v2, [...REFRESHED[event], ...REFRESHED.longRest]));
      expect(pools(c)).toEqual(LONG_REST_POOLS);
    });
});

describe('v2 resource loss and reset on a rest', () => {
  const LOSS = testEntry<Entry>('domain-cards', 'test-rest-loss-card');
  /** The card's pool step, its rest-duration effect and the effect's rest consequence. */
  const parts = (automation: V2Automation) => {
    const pool = automation.rules.flatMap(rule => rule.steps).find(step => step.type === 'resource') as Extract<Rule['steps'][number], { type: 'resource' }>;
    const effect = (automation.rules.find(rule => rule.id === 'action-use')!.steps.find(item => item.type === 'applyEffect') as { effect: Effect }).effect;
    const consequence = effect.automation!.rules.find(rule => rule.id === 'surge-rest')!;
    return { pool, effect, consequence };
  };

  /** A sheet holding the card with its effect active and the pool at `value`. */
  function surging(automation: V2Automation, value: number): CharacterSheet {
    const c = emptyCharacter('Surger');
    c.stress.on = 1;
    c.loadout = [{ name: LOSS.name, domain: 'Arcana', level: 1, recall: 0, type: 'Spell', text: '', automation } as unknown as CharacterSheet['loadout'][number]];
    const { pool, effect } = parts(automation);
    c.resources = { [pool.pool!]: value };
    const { duration, ...rest } = effect;
    c.effects = [{ ...rest, id: 'surge-1', until: duration, source: LOSS.name, sourceActorId: 'self', params: {} } as unknown as CharacterSheet['effects'][number]];
    expect(syncAutomationState(c)).toBeUndefined();
    (c.effects[0] as { sourceKey?: string }).sourceKey = c.loadout[0].instanceId;
    return c;
  }

  /** A sheet holding a feature whose `charge` pool has the step fields `fields`, and the pool at `value` (Presence -1). */
  function charger(fields: Record<string, unknown>, value: number): CharacterSheet {
    const c = emptyCharacter('Charger');
    c.traits = c.traits.map(trait => ({ ...trait, mod: trait.name === 'Presence' ? -1 : 0 }));
    const automation = { rules: [{ id: 'resources', trigger: { type: 'passive' },
      steps: [{ type: 'resource', id: 'charge', label: 'Test charge', initial: 0, pool: 'charge', ...fields }] }] } as unknown as V2Automation;
    c.features.push({ source: 'Test', name: 'Test Charger', text: '', automation });
    c.resources = { charge: value };
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('takes a long-rest loss before the rest ends effects, so an effect.expired consequence on the same pool comes after it', () => {
    // A long-rest loss of 1 on the pool, and no reset; the effect's rest consequence sets the pool to 3. Correct order: 5 - 1 = 4,
    // then the consequence sets 3. Applying the loss after the consequence would leave 2.
    const automation = structuredClone(LOSS.automation) as V2Automation;
    const { pool, consequence } = parts(automation);
    expect([pool.loss, pool.reset]).toEqual([1, undefined]);
    const set = consequence.steps.find(step => step.type === 'change' && step.operation === 'set') as { amount: number };
    set.amount = 3;
    const report = consequence.steps.find(step => step.type === 'report') as { text: string };
    const c = surging(automation, 5);
    const lines = applyRest(c, 'long');
    syncDerived(c);
    expect(lines).toEqual([report.text]);
    expect([c.effects.length, c.stress.on, c.resources![pool.pool!]]).toEqual([0, 2, 3]);
    // With the card's own consequence (set to 0): 5 - 1 = 4, then the consequence sets 0.
    const own = surging(structuredClone(LOSS.automation) as V2Automation, 5);
    applyRest(own, 'long');
    expect([own.stress.on, own.resources![pool.pool!]]).toEqual([2, 0]);
  });

  it('resets to the initial value at every rest, whatever the long-rest loss', () => {
    // [initial, max, value, rest, the expected value]; the `charge` pool resets at every rest and loses 2 at a long rest.
    for (const [initial, max, value, kind, expected] of [[3, 3, 1, 'short', 3],[0, 7, 6, 'long', 0], [2, undefined, 9, 'short', 2], [4, 4, 0, 'long', 4]] as const) {
      const c = charger({ initial, ...max !== undefined && { max }, reset: { per: 'rest' }, loss: 2 }, value);
      applyRest(c, kind);
      syncDerived(c);
      expect(c.resources!.charge, `${initial}/${max}/${value}/${kind}`).toBe(expected);
    }
  });

  it('resets to the reset value, clamped by the following sync', () => {
    // [initial, max, reset value, value, rest, the reset's period, the expected value]: a fixed value, a trait total floored above
    // the value, a negative trait total floored at 0, a value above the max, and a value kept by a short rest when the reset is
    // for a long rest.
    const cases: Array<[number, number | undefined, number | { expr: string }, number, 'short' | 'long', 'rest' | 'longRest', number]> = [
      [0, undefined, 3, 9, 'long', 'longRest', 3], [0, undefined, { expr: 'max(1, actor.stats.traits.Knowledge)' }, 0, 'long', 'longRest', 1],
      [0, undefined, { expr: 'max(0, actor.stats.traits.Presence)' }, 4, 'long', 'longRest', 0], [2, 8, 5, 1, 'short', 'rest', 5],
      [2, 3, 6, 1, 'long', 'longRest', 3], [0, undefined, 4, 7, 'short', 'longRest', 7], [3, undefined, 3, 9, 'long', 'rest', 3],
    ];
    for (const [initial, max, to, value, kind, per, expected] of cases) {
      const c = charger({ initial, ...max !== undefined && { max }, reset: { per, to } }, value);
      applyRest(c, kind);
      syncDerived(c);
      expect(c.resources!.charge, JSON.stringify([initial, max, to, value, kind, per])).toBe(expected);
    }
  });
});
