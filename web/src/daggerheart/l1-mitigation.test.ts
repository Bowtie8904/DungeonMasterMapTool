// Task L1: incoming-damage mitigation of automation v2 sources (`damage.before` rules read by the code-owned damage resolution).
// Every converting MitigationOption/MitigationWhen field and every converting catalog option is resolved through v1's real code
// (`computeDamage`/`applyDamage` with the v1 option) and through its converted v2 rule, over randomized damage, sheets and
// selections, and must give the same arithmetic, thresholds, Armor Slot use, costs, uses, blockers, order and report. The host
// half is MitigationV2Test / OnlineSessionServerTest.
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import type { Automation as V2Automation, Category } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { prepareBorrowedCard } from './copycat';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, mitigationCostText as costText, type DamageInput,
  type DamageResult } from './damage';
import { applyRest, syncResources, type Automation } from './engine';

const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

const convert = (automation: unknown, category: Category = 'classes') =>
  convertV1Automation(structuredClone(automation), category, '/automation') as unknown as V2Automation;

/** Every converting field, in combinations v1 resolves in different stages. */
const FIELDS: Automation = {
  uses: { max: 2, per: 'rest' },
  resources: [{ id: 'focus', label: 'Focus', initial: 3, max: 5 }],
  mitigation: [
    { id: 'halve', label: 'Halve', halve: true, when: { type: 'physical' }, cost: { hope: 1 }, texts: { option: '{label}: half damage' } },
    { id: 'double', label: 'Double', double: true, passive: true, when: { type: 'magic' } },
    { id: 'reduce', label: 'Reduce', reduce: '@armorScore', uses: 'source', description: 'Reduce by your Armor Score.' },
    { id: 'flat', label: 'Flat', reduce: 3, uses: { max: 1, per: 'scene' }, defaultOn: true },
    { id: 'thresholds', label: 'Thresholds', thresholds: 2, passive: true },
    { id: 'negate', label: 'Negate', negate: true, when: { severity: ['severe', 'massive'] }, cost: { stress: 2 } },
    { id: 'severity', label: 'Severity', severity: 1, when: { severity: ['major'] }, cost: { stress: '@hp' } },
    { id: 'hp', label: 'HP', hp: -1, when: { markingHp: true } },
    { id: 'marked', label: 'Marked', hp: 1, markedHpOnly: true, when: { minMarkedHp: 2 } },
    { id: 'replace', label: 'Replace', replaceHp: true, when: { lastHp: true }, cost: { hope: 3 } },
    { id: 'slots', label: 'Slots', armorSlots: 1, when: { armor: true } },
    { id: 'any', label: 'Any', armorSlots: 'any', armorSeverity: 1 },
    { id: 'armorCost', label: 'Armor cost', armorCost: { stress: 1 }, passive: true },
    { id: 'block', label: 'Block', armorBlocked: true, when: { type: 'magic' }, passive: true, texts: { name: '{source} ward' } },
    { id: 'save', label: 'Save', saveArmor: 1, when: { lastArmor: true } },
    { id: 'instead', label: 'Instead', insteadOfArmor: true, severity: 1, cost: { focus: 1 } },
    { id: 'final', label: 'Final', finalSevere: true, hp: -1 },
    { id: 'avoid', label: 'Avoid', when: { avoidsAll: true }, cost: { hope: 1 } },
    { id: 'free', label: 'Free', markedHpOnly: true, reduce: 1, cost: { armor: 1 } },
  ],
  conditionalMitigation: [
    { id: 'unmarked', label: 'Unmarked', when: { hpUnmarkedMax: 2 }, negate: true },
    { id: 'full', label: 'Full', when: { armorFull: true }, severity: 2, passive: true },
    { id: 'level', label: 'Level', when: { min: { value: '@level', at: 3 } }, reduce: 1, cost: { hp: 1 } },
    { id: 'severe', label: 'Severe only', when: { severity: ['severe'] }, halve: true, double: true, reduce: 4, hp: 1 },
  ],
};

/** A `source` use without a source limit is no limit at all in v1. */
const UNLIMITED: Automation = { mitigation: [{ id: 'free', label: 'Free', uses: 'source', reduce: 1, passive: true }] };

type Holder = { name: string; automation?: Automation; features?: Holder[] };

/** Catalog sources whose v1 mitigation converts (the rewrite now ships them as v2). */
function catalogSources(): { name: string; category: Category; automation: Automation }[] {
  const out: { name: string; category: Category; automation: Automation }[] = [];
  for (const category of ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'] as Category[])
    for (const entry of JSON.parse(v1CatalogText(category)).entries as Holder[])
      for (const { name, automation } of [entry, ...entry.features ?? []]) {
        if (!automation?.mitigation && !automation?.conditionalMitigation) continue;
        // Options with L2a's fields (required effects, dice, consequences) are compared by l2a-mitigation.test.ts.
        if ([...automation.mitigation ?? [], ...automation.conditionalMitigation ?? []].some(option => ['roll', 'storeRoll', 'storeDamage',
          'effect', 'endEffect', 'requiresEffect', 'excludesEffect', 'followUp'].some(field => Object.hasOwn(option, field)))) continue;
        try { convert(automation, category); } catch (error) {
          if (error instanceof CatalogValidationError) continue;
          throw error;
        }
        out.push({ name, category, automation });
      }
  return out;
}

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** Where a source sits on the sheet: its catalog's own slot (v1 key `armor:`, `weapon:`, `feat:`, `card:`, `item:`), or a borrowed card. */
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

/** The result with option IDs replaced by their position, so a v1 and a v2 resolution compare. */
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

function compare(name: string, v1: Automation, category: Category, seed: number, runs: number, slot: Slot = 'feature'): number {
  const v2 = convert(v1, category);
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const a = random(seed * 1000 + run), b = random(seed * 1000 + run);
    const c1 = sheet(name, v1, a, slot), c2 = sheet(name, v2, b, slot);
    const o1 = availableMitigations(c1), o2 = availableMitigations(c2);
    // The source is found in its real slot, under v1's key.
    expect(o1.length, `${name} in ${slot}`).toBeGreaterThan(0);
    expect(o2.map(m => m.key)).toEqual(o1.map(() => `${KEYS[slot]}${name}`));
    expect(o2.every(m => !m.v2?.problem), `${name} in ${slot}: ${o2.map(m => m.v2?.problem).join('; ')}`).toBe(true);
    // Order, labels and how the dialog lists each option.
    expect(o2.map(m => [m.key, m.source, m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description, m.option.texts,
      costText(m.option.cost ?? {}, c2), costText(m.option.armorCost ?? {}, c2)]), name)
      .toEqual(o1.map(m => [m.key, m.source, m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description, m.option.texts,
        costText(m.option.cost ?? {}, c1), costText(m.option.armorCost ?? {}, c1)]));
    const next = random(seed * 7919 + run);
    for (let attempt = 0; attempt < 3; attempt++) {
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const picks = o1.map(() => next(3) === 0);
      const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4) };
      const i1: DamageInput = { ...base, selected: new Set(o1.filter((_, i) => picks[i]).map(m => m.id)) };
      const i2: DamageInput = { ...base, selected: new Set(o2.filter((_, i) => picks[i]).map(m => m.id)) };
      for (const [i, m] of o1.entries())
        expect(mitigationBlocker(c2, o2[i], type, base.damage), `${name} ${m.option.id} blocker`).toBe(mitigationBlocker(c1, m, type, base.damage));
      const roll = () => 1;
      const r1 = computeDamage(c1, o1, i1, roll), r2 = computeDamage(c2, o2, i2, roll);
      const ids1 = o1.map(m => m.id), ids2 = o2.map(m => m.id);
      expect(normalized(r2, ids2), `${name} run ${run}/${attempt} ${JSON.stringify(base)} ${JSON.stringify([...i1.selected])}`)
        .toEqual(normalized(r1, ids1));
      if (r1.error || base.damage <= 0) continue;
      const s1 = applyDamage(c1, r1, type, roll), s2 = applyDamage(c2, r2, type, roll);
      expect(s2, `${name} report`).toBe(s1);
      expect(tracks(c2), `${name} tracks`).toEqual(tracks(c1));
      applied++;
      // Spent uses: the next resolution sees the same limits.
      const after1 = availableMitigations(c1), after2 = availableMitigations(c2);
      expect(after2.map(m => mitigationBlocker(c2, m, type, base.damage)), `${name} uses after applying`)
        .toEqual(after1.map(m => mitigationBlocker(c1, m, type, base.damage)));
    }
  }
  return applied;
}

describe('L1 mitigation framework: v2 damage.before rules resolve like their v1 options', () => {
  it('converts a v1 option into a damage.before rule with steps in v1\'s stages', () => {
    const rules = convert(FIELDS).rules;
    const severity = rules.find(rule => rule.id === 'mitigation-severity')!;
    expect(severity).toEqual({ id: 'mitigation-severity', label: 'Severity', trigger: { type: 'event', event: 'damage.before', activation: 'optional' },
      steps: [
        { type: 'spend', resource: { track: 'stress' }, amount: { expr: 'event.damage.markedHp' } },
        { type: 'damageGate', gate: 'severity', severity: ['major'] },
        { type: 'adjustDamage', operation: 'severity', amount: 1 },
      ] });
    expect(rules.find(rule => rule.id === 'mitigation-flat')).toMatchObject({ trigger: { activation: 'optional', defaultOn: true },
      steps: [{ type: 'use', counter: 'mitigation-flat' }, { type: 'adjustDamage', operation: 'reduce', amount: 3 }] });
    expect(rules.find(rule => rule.id === 'mitigation-block')).toMatchObject({ trigger: { activation: 'automatic' }, steps: [
      { type: 'require', when: { expr: 'event.damage.type == "magic"' }, unavailable: 'Magic damage only' },
      { type: 'adjustDamage', operation: 'blockArmor' }] });
    expect(rules.find(rule => rule.id === 'mitigation-marked')!.steps).toEqual([
      { type: 'damageGate', gate: 'minMarkedHp', amount: 2 }, { type: 'adjustDamage', operation: 'markedHp', amount: 1 }]);
    expect(rules.find(rule => rule.id === 'mitigation-armorCost')!.steps).toEqual([
      { type: 'adjustDamage', operation: 'armorCost', resource: { track: 'stress' }, amount: 1 }]);
    expect(rules.find(rule => rule.id === 'mitigation-instead')!.steps).toEqual([
      { type: 'spend', resource: { resource: 'focus' }, amount: 1 }, { type: 'damageGate', gate: 'noArmorSlot' },
      { type: 'adjustDamage', operation: 'severity', amount: 1 }]);
    expect(rules.find(rule => rule.id === 'mitigation-reduce')!.steps).toEqual([{ type: 'use', counter: 'source' },
      { type: 'adjustDamage', operation: 'reduce', amount: { expr: 'actor.stats.armorScore' } }]);
    // The options keep v1's order: mitigation, then conditionalMitigation.
    expect(rules.filter(rule => rule.trigger.type === 'event').map(rule => rule.id))
      .toEqual([...FIELDS.mitigation!, ...FIELDS.conditionalMitigation!].map(option => `mitigation-${option.id}`));
    expect(rules.find(rule => rule.id === 'limits')!.steps).toEqual([{ type: 'counter', id: 'source', max: 2, per: 'rest' },
      { type: 'counter', id: 'mitigation-flat', max: 1, per: 'scene' }]);
  });

  it('rejects what v1 resolves differently or a v2 source cannot carry yet', () => {
    const fail = (automation: unknown) => {
      try { convert(automation); } catch (error) { return (error as CatalogValidationError).diagnostics[0]; }
      return undefined;
    };
    expect(fail({ mitigation: [{ id: 'a', label: 'A', halve: true }, { id: 'a', label: 'B', negate: true }] }))
      .toMatchObject({ code: 'v1-ambiguous', path: '/automation/mitigation/1/id' });
    expect(fail({ mitigation: [{ id: 'a', label: 'A', protectionZone: true }] }))
      .toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/protectionZone' });
    // Task Z4: an attachment's mitigation converts; its rules merge into the gear's v2 automation (z4-remaining.test.ts).
    expect(fail({ attach: { to: 'armor', automation: { mitigation: [{ id: 'a', label: 'A', halve: true }] } } })).toBeUndefined();
    expect(fail({ mitigation: [{ id: 'a', label: 'A', cost: { hope: -1 } }] })).toMatchObject({ code: 'v1-cost' });
  });

  it('resolves every converting field exactly like v1 over randomized damage, sheets and selections', () => {
    expect(compare('Ward', FIELDS, 'classes', 1, 120)).toBeGreaterThan(50);
    expect(compare('Unlimited', UNLIMITED, 'classes', 2, 20)).toBeGreaterThan(5);
  }, 120_000);

  it('resolves every converting catalog option exactly like v1', () => {
    const sources = catalogSources();
    expect(sources.length).toBeGreaterThanOrEqual(34);
    const slots = new Set<Slot>();
    sources.forEach(({ name, automation, category }, i) => {
      for (const slot of SLOTS[category]) {
        slots.add(slot);
        compare(name, automation, category, 100 + i, 25, slot);
      }
    });
    expect([...slots].sort()).toEqual(['armor', 'card', 'copied', 'feature', 'heritage', 'item', 'weapon']);
  }, 120_000);

  it('makes a spent v2 mitigation use available again after the rest that refreshes it, exactly like v1', () => {
    // Live L1 entries with limited uses of each period: a long-rest, a short-rest and a scene limit.
    const picks: { category: Category; id: string; slot: Slot; per: string }[] = [
      { category: 'items', id: 'ring-of-resistance', slot: 'item', per: 'longRest' },
      { category: 'armor', id: 'dragonscale-armor', slot: 'armor', per: 'shortRest' },
      { category: 'armor', id: 'slipphase-carapace', slot: 'armor', per: 'scene' },
    ];
    for (const pick of picks) {
      const entry = (text: string) => (JSON.parse(text).entries as { id: string; name: string; automation: Automation }[])
        .find(item => item.id === pick.id)!;
      const v1 = entry(v1CatalogText(pick.category)), live = entry(liveCatalogText(pick.category));
      expect(isV2(live.automation), `${pick.id} ships as v2`).toBe(true);
      expect(isV2(v1.automation)).toBe(false);
      const sheets = [v1, live].map(source => {
        const c = mockCharacter();
        c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
        c.activeArmor = undefined; c.activeWeapons = [];
        c.hp.slots = 6; c.hp.on = 5; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 3; c.armorTrack.slots = 6; c.armorTrack.on = 0;
        mount(c, pick.slot, source.name, structuredClone(source.automation));
        expect(syncAutomationState(c)).toBeUndefined();
        return c;
      });
      const blockers = () => sheets.map(c => availableMitigations(c).map(m => mitigationBlocker(c, m, 'physical', 20)));
      const [before1, before2] = blockers();
      expect(before2).toEqual(before1);
      expect(before1).toEqual([null]);
      // Spend the use through the damage dialog's own path.
      for (const c of sheets) {
        const [option] = availableMitigations(c);
        const result = computeDamage(c, [option], { damage: 20, type: 'physical', armor: false, selected: new Set([option.id]) }, () => 1);
        expect(result.applied.map(m => m.id), pick.id).toEqual([option.id]);
        expect(applyDamage(c, result, 'physical', () => 1)).toBeTruthy();
        c.hp.on = 5; c.armorTrack.on = 0; c.stress.on = 0;
      }
      const [spent1, spent2] = blockers();
      expect(spent2).toEqual(spent1);
      expect(spent1[0]).toMatch(/^No uses left/);
      // A short rest refreshes rest, shortRest and scene limits; a long rest every rest limit, as in v1.
      for (const c of sheets) applyRest(c, 'short');
      const [short1, short2] = blockers();
      expect(short2, `${pick.id} after a short rest`).toEqual(short1);
      expect(short1[0] === null, `${pick.id} after a short rest`).toBe(pick.per !== 'longRest');
      for (const c of sheets) applyRest(c, 'long');
      const [long1, long2] = blockers();
      expect(long2, `${pick.id} after a long rest`).toEqual(long1);
      expect(long1).toEqual([null]);
    }
  });

  it('lists the options of v2 sources in v1\'s source order beside v1 sources', () => {
    const next = random(9);
    const c = sheet('First', { mitigation: [{ id: 'a', label: 'A', halve: true }] }, next);
    c.features.push({ source: 'test', name: 'Second', text: '', automation: convert({ mitigation: [{ id: 'b', label: 'B', negate: true },
      { id: 'c', label: 'C', reduce: 1 }] }) as unknown as Automation });
    c.features.push({ source: 'test', name: 'Third', text: '', automation: { mitigation: [{ id: 'd', label: 'D', reduce: 2 }] } });
    expect(syncAutomationState(c)).toBeUndefined();
    expect(availableMitigations(c).map(m => m.id)).toEqual(['feat:First/a', 'feat:Second/mitigation-b', 'feat:Second/mitigation-c', 'feat:Third/d']);
  });

  it('reports a v2 mitigation that cannot be read instead of dropping it', () => {
    const next = random(11);
    // A value that fails when the damage is resolved.
    const failing = convert({ mitigation: [{ id: 'a', label: 'A', reduce: 1 }] });
    (failing.rules[0].steps[0] as { amount: unknown }).amount = { expr: 'actor.level / (actor.level - actor.level)' };
    const c = sheet('Failing', failing, next);
    const [option] = availableMitigations(c);
    expect(option.option.label).toBe('A');
    const result = computeDamage(c, [option], { damage: 10, type: 'physical', armor: false, selected: new Set([option.id]) });
    expect(result.applied).toEqual([]);
    expect(result.inactive[option.id]).toMatch(/^A: .*zero/i);
    // A source the sheet cannot run (invalid automation) keeps one row that says so.
    const invalid = convert({ mitigation: [{ id: 'a', label: 'A', reduce: 1 }] });
    (invalid.rules[0].steps[0] as { amount: unknown }).amount = { expr: 'resources["missing"]' };
    const d = sheet('Invalid', invalid, next);
    const [row] = availableMitigations(d);
    expect(row.option).toMatchObject({ label: 'Invalid', passive: true });
    expect(computeDamage(d, [row], { damage: 10, type: 'physical', armor: false, selected: new Set() }).inactive[row.id])
      .toBe('Invalid: this automation v2 source cannot run, so its mitigation is unavailable');
  });
});
