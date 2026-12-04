// Incoming-damage mitigation of automation v2 sources (`damage.before` rules read by the code-owned damage resolution). Every
// mitigation field (FIXTURES.fields) and the mitigation sources of the catalogs (FIXTURES.catalog) are resolved over randomized
// damage, sheets and selections, and everything a resolution shows and leaves (arithmetic, thresholds, Armor Slot use, costs, uses,
// blockers, order and report) is pinned as a digest of the outcomes (DIGEST). The host half is MitigationV2Test /
// OnlineSessionServerTest.
import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import type { Automation, Category } from '../automation/schema';
import { syncAutomationState } from './automation-state';
import { prepareBorrowedCard } from './copycat';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, mitigationCostText as costText, type DamageInput,
  type DamageResult } from './damage';
import { applyRest, syncResources } from './engine';
import FIXTURES from '../test-support/fixtures/daggerheart/mitigation-framework.json';

const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

/** A mitigation source: its v2 automation, and the keys of the texts each option set itself (by rule ID), which the dialog rows
 * compare; the other required texts are compared through the rendered rows. */
type Source = { automation: unknown; ownTexts: Record<string, string[]> };
/** Every mitigation field, in combinations resolved in different stages (FIXTURES.fields), and a `source` use without a source limit,
 * which is no limit at all (FIXTURES.unlimited). */
const FIELDS = FIXTURES.fields as Source;
const UNLIMITED = FIXTURES.unlimited as Source;
/** Catalog sources with mitigation (options with required effects, dice or consequences are covered by mitigation-stored-rolls-and-effects.test.ts). */
const catalogSources = () => FIXTURES.catalog as Array<Source & { name: string; category: Category }>;
/** A fresh copy of a fixture automation. */
const copy = (automation: unknown) => structuredClone(automation) as Automation;

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** Where a source sits on the sheet: its catalog's own slot (key `armor:`, `weapon:`, `feat:`, `card:`, `item:`), or a borrowed card. */
type Slot = 'feature' | 'heritage' | 'armor' | 'weapon' | 'card' | 'copied' | 'item';

const SLOTS: Record<Category, Slot[]> = {
  ancestries: ['heritage'], communities: ['heritage'], classes: ['feature'], transformations: ['feature'], armor: ['armor'],
  weapons: ['weapon'], 'domain-cards': ['card', 'copied'], items: ['item'], consumables: ['item'],
};

const KEYS: Record<Slot, string> = { feature: 'feat:', heritage: 'feat:', armor: 'armor:', weapon: 'weapon:', card: 'card:',
  copied: 'card:Copycat/', item: 'item:' };

function mount(c: CharacterSheet, slot: Slot, name: string, automation: Automation): void {
  const card = { level: 1, domain: 'Blade', type: 'Ability', name, text: '', recall: 0, automation };
  switch (slot) {
    case 'feature': c.features.push({ source: 'test', name, text: '', automation }); break;
    case 'heritage': c.heritage.push({ source: 'test', name, text: '', automation }); break;
    case 'armor': c.activeArmor = { name, score: 3, major: 5, severe: 11, tier: 1, automation } as never; break;
    case 'weapon': c.activeWeapons = [{ name, slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Far', damage: 'd6', hands: 2, tier: 1,
      automation } as never]; break;
    case 'card': c.loadout.push(card as never); break;
    case 'copied': c.loadout.push({ level: 1, domain: 'Codex', type: 'Ability', name: 'Copycat', text: '', recall: 0,
      borrowedCard: { sourceActorId: 'ally', sourceActorName: 'Ally', card: prepareBorrowedCard(card as never) } } as never); break;
    case 'item': c.inventory.push({ name, type: 'gear', qty: 2, automation } as never); break;
  }
}

function sheet(name: string, automation: unknown, next: (n: number) => number, slot: Slot = 'feature'): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.activeWeapons = [];
  c.level = 1 + next(10);
  c.hp.slots = 4 + next(4); c.hp.on = next(c.hp.slots + 1);
  c.stress.slots = 6; c.stress.on = next(7);
  c.hope.slots = 6; c.hope.on = next(7);
  c.armorTrack.slots = next(7); c.armorTrack.on = next(c.armorTrack.slots + 1);
  mount(c, slot, name, structuredClone(automation) as Automation);
  expect(syncAutomationState(c)).toBeUndefined();
  syncResources(c);
  return c;
}

/** The result with option IDs replaced by their position. */
function normalized(r: DamageResult, ids: string[]) {
  const at = (id: string) => ids.indexOf(id);
  return {
    input: r.input, damage: r.damage, major: r.major, severe: r.severe, incoming: r.incoming, final: r.final, negated: r.negated,
    hp: r.hp, hpBeforeReplace: r.hpBeforeReplace, armorAllowed: r.armorAllowed, armorUsed: r.armorUsed, armorMarked: r.armorMarked,
    armorBlocked: r.armorBlocked, anyArmor: r.anyArmor, costs: r.costs, error: r.error,
    applied: r.applied.map(m => at(m.id)), inactive: Object.entries(r.inactive).map(([id, why]) => [at(id), why]).sort(),
  };
}

const tracks = (c: CharacterSheet) => ({ hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on, resources: c.resources });

/**
 * Resolves the options of `source` over randomized sheets, damage and selections, collecting into `outcomes` the dialog's rows, the
 * blockers, the resolution, the report, the tracks and the limits after applying.
 */
function compare(name: string, source: Source, seed: number, runs: number, slot: Slot, outcomes: unknown[]): number {
  const v2 = source.automation;
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const c2 = sheet(name, v2, random(seed * 1000 + run), slot);
    const o2 = availableMitigations(c2);
    // The source is found in its real slot, under its key.
    expect(o2.length, `${name} in ${slot}`).toBeGreaterThan(0);
    expect(o2.map(m => m.key)).toEqual(o2.map(() => `${KEYS[slot]}${name}`));
    expect(o2.every(m => !m.v2?.problem), `${name} in ${slot}: ${o2.map(m => m.v2?.problem).join('; ')}`).toBe(true);
    // Order, labels and how the dialog lists each option.
    outcomes.push(o2.map(m => [m.key, m.source, m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description, ownTexts(source, m.option),
      costText(m.option.cost ?? {}, c2), costText(m.option.armorCost ?? {}, c2)]));
    const next = random(seed * 7919 + run);
    for (let attempt = 0; attempt < 3; attempt++) {
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const picks = o2.map(() => next(3) === 0);
      const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4) };
      const i2: DamageInput = { ...base, selected: new Set(o2.filter((_, i) => picks[i]).map(m => m.id)) };
      outcomes.push(o2.map(m => mitigationBlocker(c2, m, type, base.damage)));
      const roll = () => 1;
      const r2 = computeDamage(c2, o2, i2, roll);
      outcomes.push(normalized(r2, o2.map(m => m.id)));
      if (r2.error || base.damage <= 0) continue;
      outcomes.push(applyDamage(c2, r2, type, roll), tracks(c2));
      applied++;
      // Spent uses: the next resolution sees the spent limits.
      outcomes.push(availableMitigations(c2).map(m => mitigationBlocker(c2, m, type, base.damage)));
    }
  }
  return applied;
}

/** An option's texts that the source set itself (`Source.ownTexts`). */
function ownTexts(source: Source, option: { id: string; texts?: object }): Record<string, unknown> | undefined {
  const own = source.ownTexts[option.id];
  if (!option.texts || !own) return undefined;
  return Object.fromEntries(Object.entries(option.texts).filter(([key]) => own.includes(key)));
}

const digest = (outcomes: unknown[]) => createHash('sha256').update(JSON.stringify(outcomes)).digest('hex');
/** The digests of the outcomes. */
const DIGEST = {
  fields: '5cfcb9343aeafa6477393dfbaf0e7dbb6e630d773a2db314caab7f521b7ea34d',
  catalog: 'defa0b5181743a324c4446a7a584b522619c73fb0c6495c9d84bd3e3847b4315',
};

describe('mitigation framework: v2 damage.before rules', () => {
  it('resolves every mitigation field over randomized damage, sheets and selections', () => {
    const outcomes: unknown[] = [];
    expect(compare('Ward', FIELDS, 1, 120, 'feature', outcomes)).toBeGreaterThan(50);
    expect(compare('Unlimited', UNLIMITED, 2, 20, 'feature', outcomes)).toBeGreaterThan(5);
    expect(digest(outcomes)).toBe(DIGEST.fields);
  }, 120_000);

  it('resolves every catalog mitigation option', () => {
    const sources = catalogSources();
    expect(sources.length).toBeGreaterThanOrEqual(34);
    const slots = new Set<Slot>();
    const outcomes: unknown[] = [];
    sources.forEach((source, i) => {
      for (const slot of SLOTS[source.category]) {
        slots.add(slot);
        compare(source.name, source, 100 + i, 25, slot, outcomes);
      }
    });
    expect([...slots].sort()).toEqual(['armor', 'card', 'copied', 'feature', 'heritage', 'item', 'weapon']);
    expect(digest(outcomes)).toBe(DIGEST.catalog);
  }, 120_000);

  it('makes a spent v2 mitigation use available again after the rest that refreshes it', () => {
    // Live entries with limited uses of each period: a long-rest, a short-rest and a scene limit.
    const picks: { category: Category; id: string; slot: Slot; per: string }[] = [
      { category: 'items', id: 'ring-of-resistance', slot: 'item', per: 'longRest' },
      { category: 'armor', id: 'dragonscale-armor', slot: 'armor', per: 'shortRest' },
      { category: 'armor', id: 'slipphase-carapace', slot: 'armor', per: 'scene' },
    ];
    for (const pick of picks) {
      const entry = (text: string) => (JSON.parse(text).entries as { id: string; name: string; automation: Automation }[])
        .find(item => item.id === pick.id)!;
      const live = entry(liveCatalogText(pick.category));
      expect(isV2(live.automation), `${pick.id} ships as v2`).toBe(true);
      const sheets = [live].map(source => {
        const c = mockCharacter();
        c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
        c.activeArmor = undefined; c.activeWeapons = [];
        c.hp.slots = 6; c.hp.on = 5; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 3; c.armorTrack.slots = 6; c.armorTrack.on = 0;
        mount(c, pick.slot, source.name, structuredClone(source.automation));
        expect(syncAutomationState(c)).toBeUndefined();
        return c;
      });
      const blockers = () => sheets.map(c => availableMitigations(c).map(m => mitigationBlocker(c, m, 'physical', 20)));
      const [before] = blockers();
      expect(before).toEqual([null]);
      // Spend the use through the damage dialog's own path.
      for (const c of sheets) {
        const [option] = availableMitigations(c);
        const result = computeDamage(c, [option], { damage: 20, type: 'physical', armor: false, selected: new Set([option.id]) }, () => 1);
        expect(result.applied.map(m => m.id), pick.id).toEqual([option.id]);
        expect(applyDamage(c, result, 'physical', () => 1)).toBeTruthy();
        c.hp.on = 5; c.armorTrack.on = 0; c.stress.on = 0;
      }
      const [spent] = blockers();
      expect(spent[0]).toMatch(/^No uses left/);
      // A short rest refreshes rest, shortRest and scene limits; a long rest every rest limit.
      for (const c of sheets) applyRest(c, 'short');
      const [short] = blockers();
      expect(short[0] === null, `${pick.id} after a short rest`).toBe(pick.per !== 'longRest');
      for (const c of sheets) applyRest(c, 'long');
      const [long] = blockers();
      expect(long).toEqual([null]);
    }
  });

  it('lists the options of v2 sources in the sheet\'s source order', () => {
    const next = random(9);
    // First halves (a), Second negates (b) and reduces by 1 (c), Third reduces by 2 (d).
    const c = sheet('First', copy(FIXTURES.halve), next);
    c.features.push({ source: 'test', name: 'Second', text: '', automation: copy(FIXTURES.negateAndReduce) });
    c.features.push({ source: 'test', name: 'Third', text: '', automation: copy(FIXTURES.reduce2) });
    expect(syncAutomationState(c)).toBeUndefined();
    expect(availableMitigations(c).map(m => m.id)).toEqual(['feat:First/mitigation-a', 'feat:Second/mitigation-b', 'feat:Second/mitigation-c',
      'feat:Third/mitigation-d']);
  });

  it('reports a v2 mitigation that cannot be read instead of dropping it', () => {
    const next = random(11);
    // A value that fails when the damage is resolved (an option A that reduces by 1, changed).
    const failing = copy(FIXTURES.reduce1);
    (failing.rules[0].steps[0] as { amount: unknown }).amount = { expr: 'actor.level / (actor.level - actor.level)' };
    const c = sheet('Failing', failing, next);
    const [option] = availableMitigations(c);
    expect(option.option.label).toBe('A');
    const result = computeDamage(c, [option], { damage: 10, type: 'physical', armor: false, selected: new Set([option.id]) });
    expect(result.applied).toEqual([]);
    expect(result.inactive[option.id]).toMatch(/^A: .*zero/i);
    // A source the sheet cannot run (invalid automation) keeps one row that says so.
    const invalid = copy(FIXTURES.reduce1);
    (invalid.rules[0].steps[0] as { amount: unknown }).amount = { expr: 'resources["missing"]' };
    const d = sheet('Invalid', invalid, next);
    const [row] = availableMitigations(d);
    expect(row.option).toMatchObject({ label: 'Invalid', passive: true });
    expect(computeDamage(d, [row], { damage: 10, type: 'physical', armor: false, selected: new Set() }).inactive[row.id])
      .toBe('Invalid: this automation v2 source cannot run, so its mitigation is unavailable');
  });
});
