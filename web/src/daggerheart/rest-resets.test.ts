import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { sheetSources } from './automation/dispatch';
import type { Automation as V2Automation, Effect, Rule } from '../automation/schema';
import { readAutomationState, resetAutomationCounters, resetPeriods, syncAutomationState } from './automation-state';
import { normalizeSheet, emptyCharacter, type CharacterSheet } from './data';
import { applyRest, syncDerived } from './engine';
import FIXTURES from '../test-support/fixtures/daggerheart/rest-resets.json';
import { type CounterState } from '../automation/state';

// Automation use counters and resource resets: a rest refreshes rest, shortRest and scene limits (a long rest also longRest ones) and
// resets resources by their declared reset and loss; the host's scene end refreshes scene limits and its new session scene and
// session ones. The sheet holds live catalog sources with every limit spent and the pools holding values: the `v2` sheet of
// the shared period-reset fixture. Scene ends and new sessions run on the host: their expected results are in that fixture.
// The host checks the same resets on a sheet of test catalog sources
// (OnlineServerRestAndDowntimeTest.sceneEndAndNewSessionResetTheLimitsAndPoolsOfTheirPeriods, HostPeriodResetsTest).

const POOLS = { twilight: 3, poison: 4, feedTokens: 5, tide: 3, 'slayer-dice': 4, strategic: 0, inspiration: 0 };

/** Every row of the sheet that holds automation. */
const rows = (c: CharacterSheet): Array<{ name: string; automation?: unknown }> =>
  [...c.heritage, ...c.features, ...c.loadout, ...c.activeArmor ? [c.activeArmor] : [], ...c.carriedArmor, ...c.inventory];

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

/** The counters of the sheet's records, by record key. */
function v2Counters(c: CharacterSheet): Record<string, Record<string, CounterState>> {
  return Object.fromEntries(Object.entries(readAutomationState(c)?.sources ?? {})
    .filter(([, record]) => record.counters).map(([key, record]) => [key, record.counters!]));
}

type HostEvent = 'scene' | 'session';
interface PeriodFixture {
  description: string;
  v2: CharacterSheet;
  /** What the host's `resetPeriod` leaves on the sheet: `usage` and the automation counters. */
  after: Record<HostEvent, { usage: CharacterSheet['usage']; counters: Record<string, Record<string, CounterState>>;
    /** The pools of POOLS and the Hope the host leaves (session resources and the session Hope rule). */
    pools: Record<string, number>; hope: number }>;
}
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/period-resets.json', import.meta.url));

/** The spent counters of `c` whose period is not refreshed by `periods`. */
const kept = (c: CharacterSheet, periods: string[]) => spentCounters(c).filter(entry => !periods.some(per => entry.endsWith(`/${per}`)));
const REFRESHED: Record<Rest | HostEvent, string[]> = {
  shortRest: ['rest', 'shortRest', 'scene'], longRest: ['rest', 'shortRest', 'longRest', 'scene'], scene: ['scene'], session: ['scene', 'session'],
};
/** The pools after a long rest (Strategic Approach resets to max(1, Knowledge total), Inspirational Words to Presence). */
const LONG_REST_POOLS = { ...POOLS, twilight: 0, poison: 0, feedTokens: 4, strategic: 1, inspiration: expect.any(Number) };

describe('v2 limits and resources reset by their periods', () => {
  const fixture = JSON.parse(readFileSync(FIXTURE, 'utf8')) as PeriodFixture;
  const v2 = normalizeSheet(structuredClone(fixture.v2), fixture.v2.name);
  expect(syncAutomationState(v2)).toBeUndefined();

  it('holds live v2 sources with spent counters of every period and pools with values', () => {
    expect(sheetSources(v2).problems).toEqual([]);
    const spent = spentCounters(v2);
    for (const per of ['rest', 'shortRest', 'longRest', 'scene', 'session'])
      expect(spent.some(entry => entry.endsWith(`/${per}`)), `${per} in ${spent.join(', ')}`).toBe(true);
    expect(pools(v2)).toEqual(POOLS);
    // The four reported sources keep their automation.
    for (const name of ['Hallowed Aura', 'Celestial Wings', 'Fortified Armor', 'Full Fortified Armor'])
      expect(rows(v2).find(row => row.name === name)!.automation, name).toBeTruthy();
  });

  for (const sequence of [['shortRest'], ['longRest'], ['shortRest', 'longRest']] as Rest[][])
    it(`refreshes exactly the limits of the refreshed periods after ${sequence.join(', ')}`, () => {
      const newV2 = structuredClone(v2);
      for (const event of sequence) {
        const before = structuredClone(newV2);
        apply(newV2, event);
        expect(spentCounters(newV2), event).toEqual(kept(before, REFRESHED[event]));
        expect(newV2.usage, event).toEqual(Object.fromEntries(Object.entries(before.usage).filter(([, use]) => !REFRESHED[event].includes(use.per))));
        expect(pools(newV2), event).toEqual(event === 'longRest' ? LONG_REST_POOLS : { ...pools(before), twilight: 0 });
      }
      // Something was refreshed and something kept, so the comparison is not vacuous.
      expect(spentCounters(newV2).length).toBeLessThan(spentCounters(v2).length);
    });

  it('resets each pool by its declared period and loss', () => {
    const short = structuredClone(v2);
    apply(short, 'shortRest');
    expect(pools(short)).toEqual({ ...POOLS, twilight: 0 });
    const long = structuredClone(v2);
    apply(long, 'longRest');
    expect(pools(long)).toEqual(LONG_REST_POOLS);
  });

  it('recovers a sheet saved by a rest taken before this fix: the next rest refreshes its spent counters', () => {
    // The broken state: the saved usage was cleared by a rest, but the automation counters stayed spent.
    const broken = structuredClone(v2);
    for (const key of Object.keys(broken.usage)) if (broken.usage[key].per !== 'session') delete broken.usage[key];
    const saved = normalizeSheet(JSON.parse(JSON.stringify(broken)), broken.name);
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

  // The fixture's `after` values are what the host's resetPeriod leaves (the host tests check the same rules on their own sheet).
  // Regenerate with PERIOD_FIXTURE_OUT=1 npx vitest run src/daggerheart/rest-resets.test.ts.
  if (process.env.PERIOD_FIXTURE_OUT) {
    const after = Object.fromEntries((['scene', 'session'] as const).map(event => {
      const periods = resetPeriods(event);
      const c = structuredClone(v2);
      resetAutomationCounters(c, periods);
      // The host's new session clears every session resource (the Slayer Dice first become Hope, capped by the Hope slots).
      const session = event === 'session';
      return [event, { usage: Object.fromEntries(Object.entries(v2.usage).filter(([, use]) => !periods.has(use.per))), counters: v2Counters(c),
        pools: session ? { ...POOLS, tide: 0, 'slayer-dice': 0 } : { ...POOLS },
        hope: session ? Math.min(v2.hope.slots, v2.hope.on + POOLS['slayer-dice']) : v2.hope.on }];
    }));
    writeFileSync(FIXTURE, `${JSON.stringify({ description: 'Written by web/src/daggerheart/rest-resets.test.ts: a sheet of live v2 '
      + 'catalog sources with every limit spent (v2), and what the host\'s scene end and new session leave on it. Asserted by '
      + 'rest-resets.test.ts, OnlineSessionServerTest and HostPeriodResetsTest.', v2, after }, null, 1)}\n`);
  }

  describe('at the host\'s scene end and new session (shared fixture)', () => {
    it('is the fixture\'s sheet, unchanged by loading it', () => {
      expect(fixture.v2).toEqual(JSON.parse(JSON.stringify(v2)));
    });

    for (const event of ['scene', 'session'] as const)
      it(`refreshes after ${event} exactly the refreshed periods, then rests alike`, () => {
        const expected = fixture.after[event];
        // The browser's counter rule gives what the host leaves (the host test checks the host against `expected`).
        const newV2 = structuredClone(v2);
        expect(resetAutomationCounters(newV2, resetPeriods(event))).toBeGreaterThan(0);
        expect(v2Counters(newV2)).toEqual(expected.counters);
        newV2.usage = structuredClone(expected.usage);
        expect(syncAutomationState(newV2)).toBeUndefined();
        expect(spentCounters(newV2)).toEqual(kept(v2, REFRESHED[event]));
        expect(spentCounters(newV2).length).toBeLessThan(spentCounters(v2).length);
        // A rest afterwards refreshes the rest's periods too.
        apply(newV2, 'longRest');
        expect(spentCounters(newV2)).toEqual(kept(v2, [...REFRESHED[event], ...REFRESHED.longRest]));
        expect(pools(newV2)).toEqual(LONG_REST_POOLS);
      });
  });
});

describe('v2 resource loss and reset on a rest', () => {
  /** A fresh copy of a fixture automation. */
  const copy = (automation: unknown) => structuredClone(automation) as unknown as V2Automation;

  /** A sheet holding the card with its Wild Surge effect active and the pool at `value`. */
  function surging(automation: V2Automation, value: number): CharacterSheet {
    const c = emptyCharacter('Surger');
    c.stress.on = 1;
    c.loadout = [{ name: 'Wild Surge', domain: 'Sage', level: 7, recall: 2, type: 'Spell', text: '', automation } as unknown as CharacterSheet['loadout'][number]];
    c.resources = { 'wild-surge': value };
    const step = automation.rules.find(rule => rule.id === 'action-use')!.steps.find(item => item.type === 'applyEffect');
    const { duration, ...rest } = (step as Extract<Rule['steps'][number], { type: 'applyEffect' }>).effect as Effect;
    c.effects = [{ ...rest, id: 'surge-1', until: duration, source: 'Wild Surge', sourceActorId: 'self', params: {} } as unknown as CharacterSheet['effects'][number]];
    expect(syncAutomationState(c)).toBeUndefined();
    (c.effects[0] as { sourceKey?: string }).sourceKey = c.loadout[0].instanceId;
    return c;
  }

  /** A sheet holding a feature with the automation and the `charge` pool at `value`. */
  function charger(automation: V2Automation, value: number): CharacterSheet {
    const c = emptyCharacter('Charger');
    c.features.push({ source: 'Test', name: 'Charger', text: '', automation });
    c.resources = { charge: value };
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('takes a long-rest loss before the rest ends effects, so an effect.expired consequence on the same pool comes after it', () => {
    // Wild Surge with a long-rest loss of 1 on the pool, and no reset; the effect's rest consequence sets the pool to 3. Correct
    // order: 5 - 1 = 4, then the consequence sets 3. Applying the loss after the consequence would leave 2.
    const v2Auto = copy(FIXTURES.wildSurgeWithLoss);
    const pool = v2Auto.rules.flatMap(rule => rule.steps).find(step => step.type === 'resource' && step.id === 'wild-surge') as Extract<Rule['steps'][number], { type: 'resource' }>;
    expect([pool.loss, pool.reset]).toEqual([1, undefined]);
    const effect = (v2Auto.rules.find(rule => rule.id === 'action-use')!.steps.find(item => item.type === 'applyEffect') as { effect: Effect }).effect;
    const consequence = effect.automation!.rules.find(rule => rule.id === 'surge-rest')!;
    const set = consequence.steps.find(step => step.type === 'change' && step.operation === 'set') as { amount: number };
    set.amount = 3;
    const c = surging(v2Auto, 5);
    const lines = applyRest(c, 'long');
    syncDerived(c);
    expect(lines).toEqual(['Wild Surge ends at rest: mark an additional Stress.']);
    expect([c.effects.length, c.stress.on, c.resources!['wild-surge']]).toEqual([0, 2, 3]);
    // With the card's own consequence (set to 0): 5 - 1 = 4, then the consequence sets 0.
    const newV2 = surging(copy(FIXTURES.wildSurgeWithLoss), 5);
    applyRest(newV2, 'long');
    expect([newV2.stress.on, newV2.resources!['wild-surge']]).toEqual([2, 0]);
  });

  it('resets to the initial value floored at 0 and leaves the clamp to the following resource sync', () => {
    // [initial, max, value, rest, the expected value]; the `charge` pool resets at every rest and loses 2 at a long rest.
    for (const [initial, max, value, kind, expected] of [[5, 3, 1, 'short', 3], [0, 7, 6, 'long', 0], [2, undefined, 9, 'short', 2], [4, 4, 0, 'long', 4]] as const) {
      const c = charger(copy(FIXTURES.restReset[`${initial}/${max ?? '-'}` as keyof typeof FIXTURES.restReset]), value);
      applyRest(c, kind);
      syncDerived(c);
      expect(c.resources!.charge, `${initial}/${max}/${value}/${kind}`).toBe(expected);
    }
  });

  it('resets to max(minimum, reset value or the initial value), clamped by the following sync', () => {
    // [initial, max, reset value, minimum, value, rest, the reset's period, the expected value]: a fixed value, a trait total, a floor above and
    // below the value, and a value kept by a short rest when the reset is for a long rest.
    const cases: Array<[number, number | undefined, number | string | undefined, number | undefined, number, 'short' | 'long', 'rest' | 'longRest', number]> = [
      [0, undefined, 3, undefined, 9, 'long', 'longRest', 3], [0, undefined, '@total_knowledge', 1, 0, 'long', 'longRest', 1],
      [0, undefined, '@total_presence', undefined, 4, 'long', 'longRest', 0], [2, 8, undefined, 5, 1, 'short', 'rest', 5],
      [2, 3, 6, undefined, 1, 'long', 'longRest', 3], [0, undefined, 4, 1, 7, 'short', 'longRest', 7], [3, undefined, undefined, 1, 9, 'long', 'rest', 3],
    ];
    cases.forEach(([initial, max, resetValue, minimumReset, value, kind, resetOn, expected], i) => {
      const c = charger(copy(FIXTURES.valueReset[i]), value);
      applyRest(c, kind);
      syncDerived(c);
      expect(c.resources!.charge, JSON.stringify([initial, max, resetValue, minimumReset, value, kind, resetOn])).toBe(expected);
    });
  });

  it('keeps a session resource (a session reset, its Hope by a session.started rule) through a rest', () => {
    const converted = copy(FIXTURES.sessionResources);
    const steps = converted.rules.flatMap(rule => rule.steps).filter(step => step.type === 'resource') as Array<Extract<Rule['steps'][number], { type: 'resource' }>>;
    expect(steps.map(step => step.reset)).toEqual([{ per: 'session', to: 0 }, { per: 'session', to: { expr: 'max(0, actor.base.spellcast)' } }]);
    const rule = converted.rules.find(item => item.id === 'session-hope-dice')!;
    expect(rule.trigger).toEqual({ type: 'event', event: 'session.started' });
    expect(rule.steps).toEqual([{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: { expr: 'resources["dice"]' } }]);
    // A rest never resets a session resource.
    const c = emptyCharacter('Rester');
    c.features.push({ source: 'Test', name: 'Dice', text: '', automation: converted });
    c.proficiency.on = 4;
    c.resources = { dice: 3, chaos: 2 };
    expect(syncAutomationState(c)).toBeUndefined();
    applyRest(c, 'long');
    expect([c.resources.dice, c.resources.chaos]).toEqual([3, 2]);
  });
});
