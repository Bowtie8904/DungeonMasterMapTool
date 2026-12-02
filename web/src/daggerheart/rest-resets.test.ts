import { describe, expect, it } from 'vitest';
import { sheetSources } from '../automation-v2/dispatch';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { readAutomationState, resetAutomationCounters, resetPeriods, syncAutomationState, type ResetEvent } from './automation-state';
import { armorFrom, cardFrom, type CompendiumEntry, type CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet, type CharacterSheet } from './data';
import { applyRest, syncDerived, type Automation } from './engine';

// v2 use counters and v2 resource resets follow v1's rules: a rest refreshes rest, shortRest and scene limits (a long rest also
// longRest ones) and resets resources by `resetOn`/`longRestLoss`; the host's scene end refreshes scene limits and its new
// session scene and session ones. Each case spends every limit of v1 originals and of their live (partly v2) catalog copies,
// then compares the v2 state after each event with v1's own result on the v1 originals, mapped onto v2 state.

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
];
const POOLS = { twilight: 3, poison: 4, feedTokens: 5 };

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

/** The host's scene end / new session on a sheet (`OnlineSessionServer.resetPeriod`): v1 usage and v2 counters of the periods. */
function hostReset(c: CharacterSheet, event: 'scene' | 'session'): void {
  const periods = resetPeriods(event);
  for (const key of Object.keys(c.usage)) if (periods.has(c.usage[key].per)) delete c.usage[key];
  resetAutomationCounters(c, periods);
}

function apply(c: CharacterSheet, event: ResetEvent): void {
  if (event === 'shortRest' || event === 'longRest') applyRest(c, event === 'longRest' ? 'long' : 'short');
  else hostReset(c, event);
  expect(syncAutomationState(c)).toBeUndefined();
  syncDerived(c);
}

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

  for (const sequence of [['shortRest'], ['longRest'], ['scene'], ['session'], ['scene', 'shortRest', 'session', 'longRest']] as ResetEvent[][])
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
    expect(pools(short)).toEqual({ twilight: 0, poison: 4, feedTokens: 5 });
    const long = structuredClone(v2);
    apply(long, 'longRest');
    expect(pools(long)).toEqual({ twilight: 0, poison: 0, feedTokens: 4 });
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
});
