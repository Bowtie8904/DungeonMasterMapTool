// The remaining mitigation options of automation sources: stored rolls, stored halved damage (which adds to the stored value of
// the effect already held) and the counterfactual end (an effect that ends when the option kept every HP unmarked). The option
// fields (FIXTURES.fields), frozen sources that use them (FIXTURES.sparkleweave, FIXTURES.claws) and the effect of the test card
// test-armor-aura-card are resolved through their `damage.before` rules over randomized damage, sheets, held effects, dice and
// selections, several hits in a row, and the applied effect instance must be a runnable automation source (its rules read its typed
// saved bindings). The arithmetic, dice, blockers, costs, the stored, kept and ended effects, the stored values and the report are
// pinned as a digest of that trace (with the test texts) or as literals. The host half is MitigationRulesTest and the validation and
// evaluation conformance fixtures.
import { describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { testEntry } from '../test-support/test-catalogs';
import { readFileSync } from 'node:fs';
import { sheetContext, sheetSources } from './automation/dispatch';
import type { Automation, Category, Effect } from '../automation/schema';
import { costText, rollOptionViews } from './automation/surfaces';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { derivedStats, syncResources } from './engine';
import { sheetRollEvent } from './sheet-roll-event';
import { sharedText } from './text-catalog';

import FIXTURES from '../test-support/fixtures/daggerheart/mitigation-stored-damage.json';

/**
 * Every stored-roll, stored-halved-damage and counterfactual-end option field, beside fields resolved in other stages: a Capacitor
 * that stores its d8 in a Charge effect (with a second roll option), a Pair storing 2d4, a Channel storing halved damage in a Bank,
 * and an Aura, a Ward and a Shield that end when they kept every HP unmarked.
 */
const FIELDS = FIXTURES.fields;

/** The names the options above require, apply or end, held at random before the damage. */
const HELD = ['Aura', 'Ward', 'Shield', 'Other', 'Bank'];

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** One seeded face per die, rolled in a fixed order. */
function dice(seed: number) {
  const next = random(seed);
  return (expr: string) => {
    const match = /^(\d*)d(\d+)([+-]\d+)?$/.exec(expr.trim());
    if (!match) throw new Error(`Unexpected dice ${expr}`);
    let total = Number(match[3] ?? 0);
    for (let i = 0; i < Number(match[1] || 1); i++) total += 1 + next(Number(match[2]));
    return total;
  };
}

type Slot = 'feature' | 'armor' | 'weapon' | 'card';
const SLOTS: Partial<Record<Category, Slot>> = { classes: 'feature', armor: 'armor', weapons: 'weapon', 'domain-cards': 'card' };

function baseSheet(next: (n: number) => number): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.activeWeapons = [];
  c.level = 1 + next(10);
  c.proficiency.on = 1 + next(3);
  c.hp.slots = 4 + next(4); c.hp.on = next(c.hp.slots + 1);
  c.stress.slots = 6; c.stress.on = next(7);
  c.hope.slots = 6; c.hope.on = next(7);
  c.armorTrack.slots = next(7); c.armorTrack.on = next(c.armorTrack.slots + 1);
  return c;
}

function sheet(name: string, automation: unknown, next: (n: number) => number, slot: Slot, held: readonly string[]): CharacterSheet {
  const c = baseSheet(next);
  held.forEach((effect, i) => { if (next(2)) c.effects.push({ id: `held-${i}`, name: effect, kind: 'buff', until: 'manual' } as never); });
  const copy = structuredClone(automation) as Automation;
  switch (slot) {
    case 'feature': c.features.push({ source: 'test', name, text: '', automation: copy }); break;
    case 'armor': c.activeArmor = { name, score: 3, major: 5, severe: 11, tier: 1, automation: copy } as never; break;
    case 'weapon': c.activeWeapons = [{ name, slot: 'Primary', damageType: 'magic', trait: 'Presence', range: 'Far', damage: 'd8+4', hands: 1,
      tier: 2, automation: copy } as never]; break;
    case 'card': c.loadout.push({ level: 1, domain: 'Splendor', type: 'Spell', name, text: '', recall: 0, automation: copy } as never); break;
  }
  expect(syncAutomationState(c)).toBeUndefined();
  syncResources(c);
  return c;
}

function normalized(r: DamageResult, ids: string[]) {
  const at = (id: string) => ids.indexOf(id);
  return {
    input: r.input, damage: r.damage, major: r.major, severe: r.severe, incoming: r.incoming, final: r.final, negated: r.negated,
    hp: r.hp, hpBeforeReplace: r.hpBeforeReplace, armorUsed: r.armorUsed, armorMarked: r.armorMarked, costs: r.costs, error: r.error,
    applied: r.applied.map(m => at(m.id)), inactive: Object.entries(r.inactive).map(([id, why]) => [at(id), why]).sort(),
    used: Object.entries(r.used).map(([id, faces]) => [at(id), faces]).sort(),
  };
}

/** The value an effect's `stored` roll option adds: the saved binding the instance's option reads. */
const storedValue = (e: CharacterSheet['effects'][number]) => {
  const v2 = e as { params?: Record<string, unknown>; automation?: Automation };
  return v2.automation?.rules?.some(rule => rule.id === 'option-stored') ? v2.params?.stored : undefined;
};

const state = (c: CharacterSheet) => {
  const d = derivedStats(c);
  return { hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on, resources: c.resources,
    effects: c.effects.map(e => ({ name: e.name, kind: e.kind, until: e.until, text: e.text, source: e.source, stored: storedValue(e) })),
    evasion: d.evasion, major: d.major, severe: d.severe };
};

/** A digest of everything a resolution showed and applied. */
const digest = (trace: unknown[]) => createHash('sha1').update(JSON.stringify(trace)).digest('hex');

/** Resolves damage several times in a row on the sheet and records what the player sees and the sheet keeps. */
function hits(name: string, c: CharacterSheet, seed: number, run: number, attempts: number, trace: unknown[]): number {
  let applied = 0;
  const next = random(seed * 7919 + run);
  for (let attempt = 0; attempt < attempts; attempt++) {
    const options = availableMitigations(c);
    expect(options.every(m => !m.v2?.problem), `${name}: ${options.map(m => m.v2?.problem).join('; ')}`).toBe(true);
    trace.push(options.map(m => [m.source, m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description]));
    const type = next(3) ? 'magic' as const : 'physical' as const;
    const picks = options.map(() => next(3) > 0);
    const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4) };
    const input: DamageInput = { ...base, selected: new Set(options.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
    trace.push(options.map(m => mitigationBlocker(c, m, type, base.damage)));
    const d = dice(seed * 31 + run * 7 + attempt);
    const r = computeDamage(c, options, input, d);
    trace.push(normalized(r, options.map(m => m.id)));
    if (r.error || base.damage <= 0) continue;
    trace.push(applyDamage(c, r, type, d), state(c));
    // The stored effect instance reads its typed saved bindings (`params.stored`), so it must be a runnable automation source.
    expect(sheetSources(c).problems, `${name} sources`).toEqual([]);
    applied++;
  }
  return applied;
}

/** Resolves the options over randomized sheets; returns the applied count and the trace's digest. */
function resolve(name: string, v2: unknown, category: Category, seed: number, runs: number, held: readonly string[]): { applied: number; digest: string } {
  const slot = SLOTS[category]!;
  const trace: unknown[] = [];
  let applied = 0;
  for (let run = 0; run < runs; run++) applied += hits(name, sheet(name, v2, random(seed * 1000 + run), slot, held), seed, run, 4, trace);
  return { applied, digest: digest(trace) };
}

type Holder = { id?: string; name: string; automation?: Automation; features?: Holder[] };

/** Every object of `value` (depth first) that `test` accepts. */
function walk<T>(value: unknown, test: (item: Record<string, unknown>) => boolean, out: T[] = []): T[] {
  if (Array.isArray(value)) value.forEach(item => walk(item, test, out));
  else if (value && typeof value === 'object') {
    if (test(value as Record<string, unknown>)) out.push(value as T);
    Object.values(value).forEach(item => walk(item, test, out));
  }
  return out;
}

/** The stored instance the host's batch builds for an applied effect (AutomationBatch.apply). */
function v2Instance(effect: Effect, source: string, id: string): CharacterSheet['effects'][number] {
  const { duration, bindings: _bindings, ...definition } = structuredClone(effect);
  return { ...definition, id, until: duration, source, sourceKey: '', params: {} } as unknown as CharacterSheet['effects'][number];
}

/** The roll options of the stored effect on a roll with the tags: the label and the value each adds. */
async function storedOptions(c: CharacterSheet, effect: string, tags: string[], weapon?: string) {
  const event = sheetRollEvent(c, { tags, ...weapon && { weapon: c.activeWeapons[0] } } as never);
  const { sources } = sheetSources(c);
  return (await rollOptionViews(sheetContext(c, { sources }), sources, event.roll, event.meta, () => ({ actor: c.name })))
    .filter(view => view.source.name === effect).map(view => [view.rule.label, view.value]);
}

const CLAWS_TEXT = (stored: number) => `Damage stored in the Claws of Yifang; it is added to your next damage roll with them. Stored: ${stored} damage.`;

describe('stored rolls, stored halved damage and the counterfactual end', () => {
  it('resolves every option field over randomized damage, sheets, held effects and dice', () => {
    const { applied, digest } = resolve('Ward', FIELDS, 'classes', 1, 120, HELD);
    expect(applied).toBeGreaterThan(150);
    expect(digest).toBe('db3f9d93639a9ab5484346fb56f783520706ca81');
  }, 120_000);

  it('resolves Sparkleweave and Claws of Yifang', () => {
    for (const [category, id, seed, source, expected] of [['armor', 'sparkleweave', 11, FIXTURES.sparkleweave, '665d474f908115ee698eaedb09950ef160b14488'],
      ['weapons', 'claws-of-yifang', 12, FIXTURES.claws, 'fd339b80896140af41daa9c0110fba9b5633195b']] as const) {
      const { applied, digest } = resolve(source.name, source.automation, category, seed, 40, []);
      expect(applied, id).toBeGreaterThan(40);
      expect(digest, id).toBe(expected);
    }
  }, 120_000);

  it('resolves a held armor-severity effect that ends when it kept every HP unmarked, several hits in a row', () => {
    // test-armor-aura-card: the target reduces the severity by one more threshold when marking an Armor Slot; the effect ends when
    // that reduction prevented all HP marking.
    const card = testEntry<Holder>('domain-cards', 'test-armor-aura-card');
    const v2 = walk<Effect>(card, item => typeof item.key === 'string' && typeof item.stacking === 'string')[0];
    const trace: unknown[] = [];
    let applied = 0, ended = 0;
    for (let run = 0; run < 60; run++) {
      const c = baseSheet(random(500 + run));
      c.armorTrack.slots = 6; c.armorTrack.on = 0;
      c.effects.push(v2Instance(v2, card.name, `aura-${run}`));
      expect(syncAutomationState(c)).toBeUndefined();
      syncResources(c);
      applied += hits(card.name, c, 500, run, 4, trace);
      if (!c.effects.length) ended++;
    }
    // Some runs end the aura (an Armor Slot keeps every HP unmarked), others keep it.
    expect({ applied, ended, digest: digest(trace) }).toEqual({ applied: 232, ended: 10, digest: 'b6294d739bc45e064a7a8a337b97bad3d68b058c' });
  }, 120_000);

  it('resolves a DM effect with mitigation presets (the host creates it as v2)', () => {
    const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/dm-custom-effects.json', import.meta.url), 'utf8')) as {
      cases: { name: string; definition: Record<string, unknown>; v2: Record<string, unknown> | null }[] };
    const trace: unknown[] = [];
    let applied = 0;
    for (const entry of fixture.cases.filter(item => item.v2 && JSON.stringify(item.definition).toLowerCase().includes('mitigation'))) {
      for (let run = 0; run < 25; run++) {
        const c = baseSheet(random(700 + run));
        c.effects.push(structuredClone(entry.v2!) as never);
        expect(syncAutomationState(c)).toBeUndefined();
        syncResources(c);
        applied += hits(entry.name, c, 700, run, 3, trace);
      }
    }
    expect({ applied, digest: digest(trace) }).toEqual({ applied: 138, digest: '647f6d28818c826ab74ccab7b7862adf8f83b5d3' });
  }, 120_000);

  it('offers the stored value on the next magic damage roll', async () => {
    const c = sheet('Sparkleweave', FIXTURES.sparkleweave.automation, random(3), 'armor', []);
    const [option] = availableMitigations(c);
    const r = computeDamage(c, [option], { damage: 12, type: 'magic', armor: false, selected: new Set([option.id]), rolls: {} }, () => 6);
    expect(r.error).toBeNull();
    expect(applyDamage(c, r, 'magic', () => 6)).toContain('Sparkleweave: Capacitor: stored +6 for your next magic damage roll.');
    expect(state(c)).toEqual({ hp: 3, stress: 0, hope: 5, armor: 1, resources: {}, effects: [{ name: 'Sparkleweave: Capacitor', kind: 'buff',
      until: 'manual', text: 'Add the stored Capacitor result to the next magic damage you deal. Stored: +6.', source: 'Sparkleweave', stored: 6 }],
      evasion: 12, major: 14, severe: 20 });
    expect(await storedOptions(c, 'Sparkleweave: Capacitor', ['damage', 'magic', 'magicdamage'])).toEqual([['Capacitor: stored', 6]]);
    expect(await storedOptions(c, 'Sparkleweave: Capacitor', ['damage', 'physicaldamage'])).toEqual([]);
  });

  it('adds Channeling\'s halved damage to the value already stored', () => {
    const c = sheet('Claws of Yifang', FIXTURES.claws.automation, random(4), 'weapon', []);
    c.stress.on = 0;
    const lines: string[] = [];
    for (const damage of [9, 6]) {
      const [option] = availableMitigations(c);
      const r = computeDamage(c, [option], { damage, type: 'magic', armor: false, selected: new Set([option.id]), rolls: {} }, () => 1);
      expect(r.error).toBeNull();
      lines.push(applyDamage(c, r, 'magic', () => 1)!);
    }
    // The used option and its cost, in the texts in use; the stored line is the fixture's own report text.
    const paid = `• ${sharedText('damage.used', { text: 'Channeling' })}\n• ${sharedText('damage.paid', { cost: costText([{ pool: { track: 'stress' }, amount: 1 }] as never) })}`;
    expect(lines).toEqual([
      `DAMAGE TAKEN\nMira Ashvale\n9 magic damage → 5 · ${sharedText('damage.severity.major')} · 1 HP marked\n${paid}\n• Claws of Yifang: Channeling: stored 4 damage (4 total) for the next damage roll with Claws of Yifang.`,
      `DAMAGE TAKEN\nMira Ashvale\n6 magic damage → 3 · ${sharedText('damage.severity.minor')} · 0 HP marked\n${paid}\n• Claws of Yifang: Channeling: stored 3 damage (7 total) for the next damage roll with Claws of Yifang.`]);
    expect(state(c)).toEqual({ hp: 5, stress: 2, hope: 5, armor: 0, resources: {}, effects: [{ name: 'Claws of Yifang: Channeling', kind: 'buff',
      until: 'rest', text: CLAWS_TEXT(7), source: 'Claws of Yifang', stored: 7 }], evasion: 12, major: 4, severe: 8 });
    expect(sheetSources(c).problems).toEqual([]);
  });
});
