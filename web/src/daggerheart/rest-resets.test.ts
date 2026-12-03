import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetSources } from '../automation-v2/dispatch';
import type { Automation as V2Automation, Effect, Rule } from '../automation-v2/schema';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { readAutomationState, resetAutomationCounters, resetPeriods, syncAutomationState, type CounterState } from './automation-state';
import { armorFrom, cardFrom, type CompendiumEntry, type CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet, type CharacterSheet } from './data';
import { applyRest, runAction, syncDerived, type Automation } from './engine';

// v2 use counters and v2 resource resets follow v1's rules: a rest refreshes rest, shortRest and scene limits (a long rest also
// longRest ones) and resets resources by `resetOn`/`longRestLoss`; the host's scene end refreshes scene limits and its new
// session scene and session ones. Each case spends every limit of v1 originals and of their live (partly v2) catalog copies,
// then compares the v2 state after each event with v1's own result on the v1 originals, mapped onto v2 state. Scene ends and new
// sessions run on the host: their expected results are a shared fixture that the host's real `resetPeriod` is checked against
// (OnlineSessionServerTest.sceneEndAndNewSessionMatchTheSharedPeriodResetFixture).

const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'];
const v1Files = CATEGORIES.map(category => JSON.parse(v1CatalogText(category)) as CompendiumFile);
const liveFiles = CATEGORIES.map(category => JSON.parse(liveCatalogText(category)) as CompendiumFile);
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

type Slot = 'heritage' | 'feature' | 'card' | 'armor' | 'carriedArmor' | 'item';
interface Pick { slot: Slot; category: string; id: string; feature?: string }

/** The catalog entry, or the named feature (with automation) found anywhere inside it. */
function lookup(files: CompendiumFile[], pick: Pick): CompendiumEntry {
  const entry = files.find(file => file.category === pick.category)!.entries.find(item => item.id === pick.id)!;
  expect(entry, pick.id).toBeTruthy();
  if (!pick.feature) return structuredClone(entry);
  const find = (value: unknown): CompendiumEntry | undefined => {
    if (Array.isArray(value)) { for (const item of value) { const hit = find(item); if (hit) return hit; } return undefined; }
    if (!value || typeof value !== 'object') return undefined;
    const record = value as Record<string, unknown>;
    if (record.name === pick.feature && record.automation) return record as unknown as CompendiumEntry;
    for (const [key, item] of Object.entries(record)) if (key !== 'automation') { const hit = find(item); if (hit) return hit; }
    return undefined;
  };
  const feature = find(entry);
  expect(feature, pick.feature).toBeTruthy();
  return structuredClone(feature!);
}

const PICKS: Pick[] = [
  // The named live-play reports.
  { slot: 'heritage', category: 'ancestries', id: 'aetheris', feature: 'Hallowed Aura' },
  { slot: 'heritage', category: 'ancestries', id: 'aetheris', feature: 'Celestial Wings' },
  { slot: 'card', category: 'domain-cards', id: 'book-of-grynn' }, // Arcane Deflection is one of its spells
  { slot: 'card', category: 'domain-cards', id: 'fortified-armor' },
  { slot: 'carriedArmor', category: 'armor', id: 'full-fortified-armor' },
  // Live v2 counters of every period.
  { slot: 'heritage', category: 'ancestries', id: 'faerie', feature: 'Luckbender' }, // session
  { slot: 'heritage', category: 'ancestries', id: 'goblin', feature: 'Danger Sense' }, // rest
  { slot: 'armor', category: 'armor', id: 'heartsteel-armor' }, // scene
  { slot: 'item', category: 'consumables', id: 'potion-of-spiraling-vision' }, // scene (an action's own limit)
  { slot: 'feature', category: 'classes', id: 'warrior-call-of-the-brave-foundation', feature: 'Battle Ritual' }, // longRest
  { slot: 'item', category: 'items', id: 'corrector-sprite' }, // shortRest (a roll option's own limit)
  // Live v2 shared pools with a reset or a long-rest loss.
  { slot: 'card', category: 'domain-cards', id: 'twilight-toll' }, // rest
  { slot: 'feature', category: 'classes', id: 'assassin-poisoners-guild-foundation', feature: 'Toxic Concoctions' }, // longRest
  { slot: 'feature', category: 'transformations', id: 'vampire', feature: 'Feed' }, // loss 1
  // Task RD3: session resources (cleared at a new session; the Slayer's also converted into Hope) and long-rest resets to a value.
  { slot: 'heritage', category: 'communities', id: 'seaborne', feature: 'Know the Tide' }, // session
  { slot: 'feature', category: 'classes', id: 'warrior-call-of-the-slayer-foundation', feature: 'Slayer' }, // session + sessionHope
  { slot: 'card', category: 'domain-cards', id: 'strategic-approach' }, // longRest, resetValue and minimumReset
  { slot: 'card', category: 'domain-cards', id: 'inspirational-words' }, // longRest, resetValue
];
const POOLS = { twilight: 3, poison: 4, feedTokens: 5, tide: 3, 'slayer-dice': 4, strategic: 0, inspiration: 0 };

function place(c: CharacterSheet, pick: Pick, entry: CompendiumEntry): void {
  switch (pick.slot) {
    case 'heritage': c.heritage.push({ source: `Ancestry - ${pick.id}`, name: entry.name, text: '', automation: entry.automation }); break;
    case 'feature': c.features.push({ source: `Class feature - ${pick.id}`, name: entry.name, text: '', automation: entry.automation }); break;
    case 'card': c.loadout.push(cardFrom(entry, c)); break;
    case 'armor': c.activeArmor = armorFrom(entry); break;
    case 'carriedArmor': c.carriedArmor.push(armorFrom(entry)); break;
    case 'item': c.inventory.push({ name: entry.name, note: '', type: pick.category === 'consumables' ? 'consumable' : 'gear', qty: 2,
      capped: pick.category === 'consumables', automation: entry.automation }); break;
  }
}

/** Every row of the sheet with the pick it came from, in placement order. */
function rows(c: CharacterSheet): Array<{ pick: Pick; row: { name: string; automation?: unknown; spells?: unknown } }> {
  const lists: Record<Slot, Array<{ name: string; automation?: unknown; spells?: unknown }>> = {
    heritage: c.heritage, feature: c.features, card: c.loadout, armor: c.activeArmor ? [c.activeArmor] : [],
    carriedArmor: c.carriedArmor, item: c.inventory };
  const used = new Map<Slot, number>();
  return PICKS.map(pick => {
    const index = used.get(pick.slot) ?? 0;
    used.set(pick.slot, index + 1);
    return { pick, row: lists[pick.slot][index] };
  });
}

/** Marks one use of every v1 limit of the sheet's v1 rows, under v1's usage keys. */
function spendV1(c: CharacterSheet): void {
  const spend = (key: string, uses: unknown) => {
    if (uses && typeof uses === 'object') c.usage[key] = { used: 1, per: (uses as { per: never }).per };
  };
  const automation = (key: string, auto: Automation | undefined) => {
    if (!auto) return;
    spend(key, auto.uses);
    for (const field of ['actions', 'conditionalActions', 'rollTriggers', 'conditionalRollTriggers'] as const)
      for (const action of (auto as Record<string, Array<{ id: string; uses?: unknown }> | undefined>)[field] ?? [])
        spend(`${key}:action:${action.id}`, action.uses);
    for (const field of ['rollOptions', 'conditionalRollOptions'] as const)
      for (const option of (auto as Record<string, Array<{ id: string; uses?: unknown }> | undefined>)[field] ?? [])
        spend(`${key}:roll:${option.id}`, option.uses);
    for (const field of ['mitigation', 'conditionalMitigation'] as const)
      for (const option of (auto as Record<string, Array<{ id: string; uses?: unknown }> | undefined>)[field] ?? [])
        spend(`${key}:mitigation:${option.id}`, option.uses);
  };
  for (const { pick, row } of rows(c)) {
    const prefix = pick.slot === 'heritage' || pick.slot === 'feature' ? 'feat' : pick.slot === 'card' ? 'card'
      : pick.slot === 'item' ? 'item' : 'armor';
    automation(`${prefix}:${row.name}`, row.automation as Automation);
    for (const spell of (row.spells as Array<{ name: string; automation?: Automation }> | undefined) ?? [])
      automation(`${prefix}:${row.name}/${spell.name}`, spell.automation);
  }
}

/** A character holding the v1 originals with every limit spent and the pools holding values. */
function v1Sheet(): CharacterSheet {
  const c = emptyCharacter('Rester');
  c.mancer = { done: true };
  c.level = 5;
  c.hope.on = 3;
  c.proficiency.on = 4; // the Slayer Dice pool holds up to the Proficiency
  for (const pick of PICKS) place(c, pick, lookup(v1Files, pick));
  for (const { row } of rows(c)) expect(isV2(row.automation), row.name).toBe(false);
  spendV1(c);
  c.resources = { ...c.resources, ...POOLS };
  syncAutomationState(c);
  syncDerived(c);
  return c;
}

/** The same sheet with every row's automation replaced by its live catalog copy, its state synced (task B's legacy mapping). */
function migrate(saved: CharacterSheet): CharacterSheet {
  const c = normalizeSheet(JSON.parse(JSON.stringify(saved)), saved.name);
  for (const { pick, row } of rows(c)) {
    const live = lookup(liveFiles, pick);
    row.automation = live.automation;
    if (live.spells) row.spells = structuredClone(live.spells);
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** v2 counters of the sheet: source name, counter ID and the use count of every spent one. */
function spentCounters(c: CharacterSheet): string[] {
  const state = readAutomationState(c);
  return Object.values(state?.sources ?? {}).filter(record => !record.legacy)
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

/** The counters of the sheet's non-legacy (v2) records, by record key; the host also refreshes legacy mirrors. */
function v2Counters(c: CharacterSheet): Record<string, Record<string, CounterState>> {
  return Object.fromEntries(Object.entries(readAutomationState(c)?.sources ?? {})
    .filter(([, record]) => !record.legacy && record.counters).map(([key, record]) => [key, record.counters!]));
}

type HostEvent = 'scene' | 'session';
interface PeriodFixture {
  description: string;
  v1: CharacterSheet;
  v2: CharacterSheet;
  /** What the host's `resetPeriod` leaves on each sheet: `usage` (the same on both) and the v2 sheet's v2 counters. */
  after: Record<HostEvent, { usage: CharacterSheet['usage']; counters: Record<string, Record<string, CounterState>>;
    /** The pools of POOLS and the Hope the host leaves on both sheets (task RD3: session resources and sessionHope). */
    pools: Record<string, number>; hope: number }>;
}
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/period-resets.json', import.meta.url));

describe('v2 limits and resources reset like v1 usage and resources', () => {
  const v1 = v1Sheet();
  const v2 = migrate(v1);

  it('holds live v2 sources with spent counters of every period and pools with values', () => {
    expect(sheetSources(v2).problems).toEqual([]);
    const spent = spentCounters(v2);
    for (const per of ['rest', 'shortRest', 'longRest', 'scene', 'session'])
      expect(spent.some(entry => entry.endsWith(`/${per}`)), `${per} in ${spent.join(', ')}`).toBe(true);
    expect(pools(v2)).toEqual(POOLS);
    // The four reported sources keep their limits as v1 sources in the live catalogs (they do not fully convert yet).
    for (const name of ['Hallowed Aura', 'Celestial Wings', 'Fortified Armor', 'Full Fortified Armor'])
      expect(rows(v2).find(({ row }) => row.name === name)!.row.automation, name).toBeTruthy();
  });

  for (const sequence of [['shortRest'], ['longRest'], ['shortRest', 'longRest']] as Rest[][])
    it(`refreshes exactly the limits v1 refreshes after ${sequence.join(', ')}`, () => {
      const oldV1 = structuredClone(v1);
      const newV2 = structuredClone(v2);
      for (const event of sequence) {
        apply(oldV1, event);
        apply(newV2, event);
        // v1's result on the v1 originals, mapped onto v2 state, is what the v2 sheet must hold.
        const expected = migrate(oldV1);
        expect(spentCounters(newV2), event).toEqual(spentCounters(expected));
        expect(newV2.usage, event).toEqual(oldV1.usage);
        expect(pools(newV2), event).toEqual(pools(oldV1));
      }
      // Something was refreshed and something kept, so the comparison is not vacuous.
      expect(spentCounters(newV2).length).toBeLessThan(spentCounters(v2).length);
    });

  it('resets each pool by its declared period and loss, as v1 resets the v1 resources', () => {
    const short = structuredClone(v2);
    apply(short, 'shortRest');
    expect(pools(short)).toEqual({ ...POOLS, twilight: 0 });
    const long = structuredClone(v2);
    apply(long, 'longRest');
    // Task RD3: Strategic Approach resets to max(1, Knowledge total); Inspirational Words to the Presence total.
    expect(pools(long)).toEqual({ ...POOLS, twilight: 0, poison: 0, feedTokens: 4, strategic: 1, inspiration: expect.any(Number) });
  });

  it('recovers a sheet saved by a rest taken before this fix: the next rest refreshes its spent counters', () => {
    // The broken state: v1 usage was cleared by a rest, but the v2 counters stayed spent.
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

  // The fixture's `after` values are what the host's real resetPeriod leaves (asserted by the Java test on the same file).
  // Regenerate with PERIOD_FIXTURE_OUT=1 npx vitest run src/daggerheart/rest-resets.test.ts, then run the Java test.
  if (process.env.PERIOD_FIXTURE_OUT) {
    const after = Object.fromEntries((['scene', 'session'] as const).map(event => {
      const periods = resetPeriods(event);
      const c = structuredClone(v2);
      resetAutomationCounters(c, periods);
      // v1's host: a new session clears every session resource (the Slayer Dice first become Hope, capped by the Hope slots).
      const session = event === 'session';
      return [event, { usage: Object.fromEntries(Object.entries(v1.usage).filter(([, use]) => !periods.has(use.per))), counters: v2Counters(c),
        pools: session ? { ...POOLS, tide: 0, 'slayer-dice': 0 } : { ...POOLS },
        hope: session ? Math.min(v1.hope.slots, v1.hope.on + POOLS['slayer-dice']) : v1.hope.on }];
    }));
    writeFileSync(FIXTURE, `${JSON.stringify({ description: 'Written by web/src/daggerheart/rest-resets.test.ts: a sheet of v1 '
      + 'originals with every limit spent (v1), the same sheet with the live catalog copies (v2), and what the host\'s scene end and '
      + 'new session leave on them. Asserted by rest-resets.test.ts and OnlineSessionServerTest.', v1, v2, after }, null, 1)}\n`);
  }

  describe('at the host\'s scene end and new session (shared fixture)', () => {
    const fixture = JSON.parse(readFileSync(FIXTURE, 'utf8')) as PeriodFixture;

    it('is the fixture of the sheets built here', () => {
      expect(fixture.v1).toEqual(JSON.parse(JSON.stringify(v1)));
      expect(fixture.v2).toEqual(JSON.parse(JSON.stringify(v2)));
    });

    for (const event of ['scene', 'session'] as const)
      it(`refreshes after ${event} exactly what v1 refreshes, then rests alike`, () => {
        const expected = fixture.after[event];
        // The browser's counter rule gives what the host leaves (the host test checks the host against `expected`).
        const newV2 = structuredClone(v2);
        expect(resetAutomationCounters(newV2, resetPeriods(event))).toBeGreaterThan(0);
        expect(v2Counters(newV2)).toEqual(expected.counters);
        newV2.usage = structuredClone(expected.usage);
        expect(syncAutomationState(newV2)).toBeUndefined();
        // Parity: v1's usage after the host's reset, mapped onto v2 state, is what the v2 sheet holds.
        const oldV1 = structuredClone(v1);
        oldV1.usage = structuredClone(expected.usage);
        expect(spentCounters(newV2)).toEqual(spentCounters(migrate(oldV1)));
        expect(spentCounters(newV2).length).toBeLessThan(spentCounters(v2).length);
        // A rest afterwards stays in step.
        apply(oldV1, 'longRest');
        apply(newV2, 'longRest');
        expect(spentCounters(newV2)).toEqual(spentCounters(migrate(oldV1)));
        expect(pools(newV2)).toEqual(pools(oldV1));
      });
  });

  it('refreshes v2 rest limits through a v1 refreshUses action, as it refreshes v1 usage', () => {
    const tea = lookup(v1Files, { slot: 'item', category: 'consumables', id: 'cockerel-claw-tea' });
    const auto = tea.automation as Automation;
    expect(auto.actions![0].refreshUses).toBe('long');
    const [oldV1, newV2] = [structuredClone(v1), structuredClone(v2)];
    for (const c of [oldV1, newV2]) {
      c.inventory.push({ name: tea.name, note: '', type: 'consumable', qty: 1, capped: true, automation: structuredClone(auto) });
      expect(syncAutomationState(c)).toBeUndefined();
    }
    const fixed = () => 1;
    const v1Log = runAction(oldV1, `item:${tea.name}`, auto, auto.actions![0], tea.name, fixed);
    const v2Log = runAction(newV2, `item:${tea.name}`, auto, auto.actions![0], tea.name, fixed);
    expect(syncAutomationState(oldV1)).toBeUndefined();
    expect(syncAutomationState(newV2)).toBeUndefined();
    expect(spentCounters(newV2)).toEqual(spentCounters(migrate(oldV1)));
    expect(newV2.usage).toEqual(oldV1.usage);
    // Only scene and session limits stay spent; the log counts the v2 counters too.
    expect(spentCounters(newV2).length).toBeGreaterThan(0);
    expect(spentCounters(newV2).every(entry => /\/(scene|session)$/.test(entry))).toBe(true);
    const count = (log: unknown) => Number(/refreshed (\d+) limited/.exec(JSON.stringify(log))?.[1]);
    expect(count(v2Log)).toBeGreaterThan(count(v1Log));
  });
});

describe('v2 resource loss and reset follow v1 applyRest exactly', () => {
  const v1Surge = (lookup(v1Files, { slot: 'card', category: 'domain-cards', id: 'wild-surge' }).automation) as Automation;
  const convert = (automation: unknown) => convertV1Automation(structuredClone(automation), 'domain-cards', '/automation') as unknown as V2Automation;

  /** A sheet holding the card (v1 or v2 automation) with its Wild Surge effect active and the pool at `value`. */
  function surging(automation: Automation | V2Automation, value: number): CharacterSheet {
    const c = emptyCharacter('Surger');
    c.stress.on = 1;
    c.loadout = [{ name: 'Wild Surge', domain: 'Sage', level: 7, recall: 2, type: 'Spell', text: '', automation } as CharacterSheet['loadout'][number]];
    c.resources = { 'wild-surge': value };
    if (Object.hasOwn(automation, 'rules')) {
      const step = (automation as V2Automation).rules.find(rule => rule.id === 'action-use')!.steps.find(item => item.type === 'applyEffect');
      const { duration, ...rest } = (step as Extract<Rule['steps'][number], { type: 'applyEffect' }>).effect as Effect;
      c.effects = [{ ...rest, id: 'surge-1', until: duration, source: 'Wild Surge', sourceActorId: 'self', params: {} } as unknown as CharacterSheet['effects'][number]];
    } else {
      const effect = ((automation as Automation).actions![0].steps![2] as unknown as { effect: Record<string, unknown> }).effect;
      c.effects = [{ ...structuredClone(effect), id: 'surge-1', source: 'Wild Surge' } as unknown as CharacterSheet['effects'][number]];
    }
    expect(syncAutomationState(c)).toBeUndefined();
    if (Object.hasOwn(automation, 'rules')) (c.effects[0] as { sourceKey?: string }).sourceKey = c.loadout[0].instanceId;
    return c;
  }

  it('takes a long-rest loss before the rest ends effects, so an effect.expired consequence on the same pool comes after it', () => {
    // v1: longRestLoss on the pool, and no reset; the effect's rest consequence sets the pool to 3. Correct order: 5 - 1 = 4,
    // then the consequence sets 3. Applying the loss after the consequence would leave 2.
    const v1Auto = structuredClone(v1Surge);
    const resource = v1Auto.resources!.find(item => item.id === 'wild-surge')!;
    delete resource.resetOn;
    resource.longRestLoss = 1;
    const v2Auto = convert(v1Auto);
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
    // With v1's own consequence (set to 0), v1 and v2 agree too.
    const [oldV1, newV2] = [surging(v1Auto, 5), surging(convert(v1Auto), 5)];
    applyRest(oldV1, 'long');
    applyRest(newV2, 'long');
    expect([newV2.stress.on, newV2.resources!['wild-surge']]).toEqual([oldV1.stress.on, oldV1.resources!['wild-surge']]);
  });

  it('resets to the initial value floored at 0 and leaves the clamp to the following resource sync, as v1', () => {
    for (const [initial, max, value, kind] of [[5, 3, 1, 'short'], [0, 7, 6, 'long'], [2, undefined, 9, 'short'], [4, 4, 0, 'long']] as const) {
      const v1Auto: Automation = { resources: [{ id: 'charge', label: 'Charge', initial, ...max !== undefined && { max }, resetOn: 'rest', longRestLoss: 2 }] };
      const sheets = [v1Auto, convert(v1Auto)].map(automation => {
        const c = emptyCharacter('Charger');
        c.features.push({ source: 'Test', name: 'Charger', text: '', automation: automation as Automation });
        c.resources = { charge: value };
        expect(syncAutomationState(c)).toBeUndefined();
        return c;
      });
      for (const c of sheets) { applyRest(c, kind); syncDerived(c); }
      expect(sheets[1].resources!.charge, `${initial}/${max}/${value}/${kind}`).toBe(sheets[0].resources!.charge);
    }
  });

  it('resets to max(minimumReset, resetValue or the initial value) like v1 (task RD3), clamped by the following sync', () => {
    // [initial, max, resetValue, minimumReset, value, rest]: a fixed value, a trait total, a floor above and below the value, and a
    // value kept by a short rest when the reset is for a long rest.
    const cases: Array<[number, number | undefined, number | string | undefined, number | undefined, number, 'short' | 'long', 'rest' | 'longRest']> = [
      [0, undefined, 3, undefined, 9, 'long', 'longRest'], [0, undefined, '@total_knowledge', 1, 0, 'long', 'longRest'],
      [0, undefined, '@total_presence', undefined, 4, 'long', 'longRest'], [2, 8, undefined, 5, 1, 'short', 'rest'],
      [2, 3, 6, undefined, 1, 'long', 'longRest'], [0, undefined, 4, 1, 7, 'short', 'longRest'], [3, undefined, undefined, 1, 9, 'long', 'rest'],
    ];
    for (const [initial, max, resetValue, minimumReset, value, kind, resetOn] of cases) {
      const v1Auto: Automation = { resources: [{ id: 'charge', label: 'Charge', initial, ...max !== undefined && { max }, resetOn,
        ...resetValue !== undefined && { resetValue }, ...minimumReset !== undefined && { minimumReset } }] };
      const sheets = [v1Auto, convert(v1Auto)].map(automation => {
        const c = emptyCharacter('Charger');
        c.features.push({ source: 'Test', name: 'Charger', text: '', automation: automation as Automation });
        c.resources = { charge: value };
        expect(syncAutomationState(c)).toBeUndefined();
        return c;
      });
      for (const c of sheets) { applyRest(c, kind); syncDerived(c); }
      const label = JSON.stringify([initial, max, resetValue, minimumReset, value, kind, resetOn]);
      expect(sheets[1].resources!.charge, label).toBe(sheets[0].resources!.charge);
      if (minimumReset !== undefined && (kind === 'long' || resetOn === 'rest')) expect(sheets[1].resources!.charge, label).toBeGreaterThanOrEqual(minimumReset);
    }
  });

  it('rejects resetValue and minimumReset without resetOn, and a session resource that also resets at a rest (v1 reads them separately)', () => {
    for (const resource of [{ resetValue: 2 }, { minimumReset: 1 }, { sessionReset: 1 }, { sessionHope: true }, { session: true, resetOn: 'rest' }]) {
      let error: unknown;
      try { convert({ resources: [{ id: 'charge', label: 'Charge', initial: 0, ...resource }] }); } catch (e) { error = e; }
      expect(error, JSON.stringify(resource)).toBeInstanceOf(CatalogValidationError);
    }
  });

  it('converts a session resource to a session reset and sessionHope to a session.started rule', () => {
    const converted = convert({ resources: [{ id: 'dice', label: 'Dice', initial: 0, max: '@proficiency', session: true, sessionHope: true },
      { id: 'chaos', label: 'Chaos', initial: 0, session: true, sessionReset: '@spellcast' }] });
    const steps = converted.rules.flatMap(rule => rule.steps).filter(step => step.type === 'resource') as Array<Extract<Rule['steps'][number], { type: 'resource' }>>;
    expect(steps.map(step => step.reset)).toEqual([{ per: 'session', to: 0 }, { per: 'session', to: { expr: 'max(0, actor.base.spellcast)' } }]);
    const rule = converted.rules.find(item => item.id === 'session-hope-dice')!;
    expect(rule.trigger).toEqual({ type: 'event', event: 'session.started' });
    expect(rule.steps).toEqual([{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: { expr: 'resources["dice"]' } }]);
    // A rest never resets a session resource (v1 has no rest reset for it).
    const c = emptyCharacter('Rester');
    c.features.push({ source: 'Test', name: 'Dice', text: '', automation: converted as unknown as Automation });
    c.proficiency.on = 4;
    c.resources = { dice: 3, chaos: 2 };
    expect(syncAutomationState(c)).toBeUndefined();
    applyRest(c, 'long');
    expect([c.resources.dice, c.resources.chaos]).toEqual([3, 2]);
  });
});
