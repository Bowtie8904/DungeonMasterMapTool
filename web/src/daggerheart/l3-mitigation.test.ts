// Task L3: the remaining mitigation options of automation v2 sources: stored rolls (`storeRoll`), stored halved damage
// (`storeHalvedDamage`, which adds to the stored value of the effect already held) and the counterfactual end
// (`endEffectIfNoHp`). Every converting field and every catalog option that converts with them (Sparkleweave, Claws of Yifang,
// Shield Aura's effect) is resolved through v1's real code (`computeDamage`/`applyDamage` with the v1 option) and through its
// converted `damage.before` rule, over randomized damage, sheets, held effects, dice and selections, several hits in a row: the
// arithmetic, dice, blockers, costs, the stored, kept and ended effects, the stored values and the report must match, and the
// applied effect instance must be a runnable v2 source (its rules read its typed saved bindings). The host half is
// MitigationRulesTest and the validation and evaluation conformance fixtures.
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { readFileSync } from 'node:fs';
import { convertV1Automation, convertV1EffectInstance } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import type { Automation as V2Automation, Category, Effect } from '../automation-v2/schema';
import { rollOptionViews } from '../automation-v2/surfaces';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { addEffect, availableRollOptions, derivedStats, syncResources, type Automation, type EffectDef } from './engine';
import { sheetRollEvent } from './sheet-roll-event';

const convert = (automation: unknown, category: Category = 'classes') =>
  convertV1Automation(structuredClone(automation), category, '/automation') as unknown as V2Automation;

const CHARGE: EffectDef = { name: 'Charge', kind: 'buff', until: 'manual', text: 'Add the {charge}. ',
  rollOptions: [{ id: 'stored', label: 'Charge: stored', roll: 'damage', value: 0, magicOnly: true, defaultOn: true,
    endEffect: 'Charge' } as never, { id: 'other', label: 'Other', roll: 'damage', value: 1 } as never] };
const BANK: EffectDef = { name: 'Bank', kind: 'buff', until: 'rest', text: 'Banked.',
  rollOptions: [{ id: 'stored', label: 'Bank: stored', roll: 'damage', value: 0, defaultOn: true, endEffect: 'Bank' } as never] };

/** Every converting L3 field, beside L1/L2a fields v1 resolves in other stages. */
const FIELDS: Automation = {
  uses: { max: 3, per: 'rest' },
  mitigation: [
    { id: 'capacitor', label: 'Capacitor', when: { type: 'magic' }, roll: { sides: 8 }, uses: 'source', storeRoll: CHARGE },
    { id: 'pair', label: 'Pair', roll: { count: 2, sides: 4 }, storeRoll: { ...BANK, name: 'Pair', rollOptions: [] } },
    { id: 'channel', label: 'Channel', halve: true, cost: { stress: 1 }, storeHalvedDamage: BANK },
    { id: 'aura', label: 'Aura', passive: true, when: { armor: true }, armorSeverity: 1, endEffectIfNoHp: 'Aura' },
    { id: 'ward', label: 'Ward', requiresEffect: 'Ward', reduce: 3, roll: { sides: 4 }, endEffectIfNoHp: 'Ward', endEffect: 'Other' },
    { id: 'shield', label: 'Shield', severity: 1, endEffectIfNoHp: 'Shield', defaultOn: true },
  ],
};

/** The names the options above require, apply or end, held at random before the damage. */
const HELD = ['Aura', 'Ward', 'Shield', 'Other', 'Bank'];

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** One seeded face per die, so both resolutions roll the same faces in the same order. */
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
  held.forEach((effect, i) => { if (next(2)) c.effects.push({ id: `held-${i}`, name: effect, kind: 'buff', until: 'manual', modifiers: [] } as never); });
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

/** The value an effect's `stored` roll option adds: v1's option value, or the saved binding a v2 instance's option reads. */
const storedValue = (e: CharacterSheet['effects'][number]) => {
  const v2 = e as { params?: Record<string, unknown>; automation?: V2Automation };
  return e.rollOptions?.find(option => option.id === 'stored')?.value
    ?? (v2.automation?.rules?.some(rule => rule.id === 'option-stored') ? v2.params?.stored : undefined);
};

const state = (c: CharacterSheet) => {
  const d = derivedStats(c);
  return { hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on, resources: c.resources,
    effects: c.effects.map(e => ({ name: e.name, kind: e.kind, until: e.until, text: e.text, source: e.source, stored: storedValue(e) })),
    evasion: d.evasion, major: d.major, severe: d.severe };
};

/** Resolves the same damage several times in a row on both sheets and compares what the player sees and the sheet keeps. */
function hits(name: string, c1: CharacterSheet, c2: CharacterSheet, seed: number, run: number, attempts: number): number {
  let applied = 0;
  const next = random(seed * 7919 + run);
  for (let attempt = 0; attempt < attempts; attempt++) {
    const o1 = availableMitigations(c1), o2 = availableMitigations(c2);
    expect(o2.map(m => [m.source, m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description]), name)
      .toEqual(o1.map(m => [m.source, m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description]));
    expect(o2.every(m => !m.v2?.problem), `${name}: ${o2.map(m => m.v2?.problem).join('; ')}`).toBe(true);
    const type = next(3) ? 'magic' as const : 'physical' as const;
    const picks = o1.map(() => next(3) > 0);
    const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4) };
    const i1: DamageInput = { ...base, selected: new Set(o1.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
    const i2: DamageInput = { ...base, selected: new Set(o2.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
    for (const [i, m] of o1.entries())
      expect(mitigationBlocker(c2, o2[i], type, base.damage), `${name} ${m.option.id} blocker`).toBe(mitigationBlocker(c1, m, type, base.damage));
    const roll = seed * 31 + run * 7 + attempt;
    const d1 = dice(roll), d2 = dice(roll);
    const r1 = computeDamage(c1, o1, i1, d1), r2 = computeDamage(c2, o2, i2, d2);
    expect(normalized(r2, o2.map(m => m.id)), `${name} run ${run}/${attempt} ${JSON.stringify(base)}`).toEqual(normalized(r1, o1.map(m => m.id)));
    if (r1.error || base.damage <= 0) continue;
    const s1 = applyDamage(c1, r1, type, d1), s2 = applyDamage(c2, r2, type, d2);
    expect(s2, `${name} report`).toBe(s1);
    expect(state(c2), `${name} sheet`).toEqual(state(c1));
    // The stored effect instance reads its typed saved bindings (`params.stored`), so it must be a runnable v2 source.
    expect(sheetSources(c2).problems, `${name} sources`).toEqual([]);
    applied++;
  }
  return applied;
}

function compare(name: string, v1: Automation, category: Category, seed: number, runs: number, held: readonly string[]): number {
  const v2 = convert(v1, category);
  const slot = SLOTS[category]!;
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const c1 = sheet(name, v1, random(seed * 1000 + run), slot, held), c2 = sheet(name, v2, random(seed * 1000 + run), slot, held);
    applied += hits(name, c1, c2, seed, run, 4);
  }
  return applied;
}

type Holder = { id?: string; name: string; automation?: Automation; features?: Holder[] };
const entryOf = (text: string, id: string): Holder => (JSON.parse(text).entries as Holder[]).find(entry => entry.id === id)!;

/** Every object of `value` (depth first) that `test` accepts. */
function walk<T>(value: unknown, test: (item: Record<string, unknown>) => boolean, out: T[] = []): T[] {
  if (Array.isArray(value)) value.forEach(item => walk(item, test, out));
  else if (value && typeof value === 'object') {
    if (test(value as Record<string, unknown>)) out.push(value as T);
    Object.values(value).forEach(item => walk(item, test, out));
  }
  return out;
}

/** The stored instance the host's batch builds for an applied v2 effect (AutomationBatch.apply). */
function v2Instance(effect: Effect, source: string, id: string): CharacterSheet['effects'][number] {
  const { duration, bindings: _bindings, ...definition } = structuredClone(effect);
  return { ...definition, id, until: duration, source, sourceKey: '', params: {} } as unknown as CharacterSheet['effects'][number];
}

/** v1's and v2's roll options of the stored effect on a roll with the tags: the label and the value each adds. */
async function storedOptions(c1: CharacterSheet, c2: CharacterSheet, effect: string, tags: string[], weapon?: string) {
  const v1 = availableRollOptions(c1, tags, weapon ? { name: weapon } as never : undefined).filter(option => option.source === effect)
    .map(option => [option.option.label, option.option.value]);
  const event = sheetRollEvent(c2, { tags, ...weapon && { weapon: c2.activeWeapons[0] } } as never);
  const { sources } = sheetSources(c2);
  const v2 = (await rollOptionViews(sheetContext(c2, { sources }), sources, event.roll, event.meta, () => ({ actor: c2.name })))
    .filter(view => view.source.name === effect).map(view => [view.rule.label, view.value]);
  return { v1, v2 };
}

describe('L3 mitigation: stored rolls, stored halved damage and the counterfactual end resolve like their v1 options', () => {
  it('converts the fields into consequence steps in v1\'s order', () => {
    const rules = convert(FIELDS).rules;
    const rule = (id: string) => rules.find(item => item.id === `mitigation-${id}`)!;
    expect(rule('capacitor').steps[2]).toEqual({ type: 'damageDice', dice: { count: 1, sides: 8 }, as: 'dice' });
    const stored = rule('capacitor').steps[3] as Extract<V2Automation['rules'][number]['steps'][number], { type: 'branch' }>;
    expect(stored.condition).toEqual({ expr: 'results.dice.total > 0' });
    expect(stored.then[0]).toEqual({ type: 'report', text: 'Charge: stored +{stored} for your next magic damage roll.',
      values: { stored: { expr: 'results.dice.total' } } });
    // v1 overwrites the `stored` option's value and appends the value to the (literal) text.
    expect(stored.then[1]).toMatchObject({ type: 'applyEffect', effect: { key: 'Charge', stacking: 'replaceKey',
      text: 'Add the {{charge}}.  Stored: +{stored}.', bindings: { stored: { expr: 'results.dice.total' } } } });
    const option = (stored.then[1] as { effect: Effect }).effect.automation!.rules;
    expect(option.find(item => item.id === 'option-stored')!.steps[0]).toEqual({ type: 'rollModifier', value: { expr: 'params.stored' } });
    expect(option.find(item => item.id === 'option-other')!.steps[0]).toEqual({ type: 'rollModifier', value: 1 });
    const channel = rule('channel').steps.at(-1) as Extract<V2Automation['rules'][number]['steps'][number], { type: 'branch' }>;
    expect(JSON.stringify(channel.condition)).toContain('effectParam(\\"Bank\\", \\"stored\\", 0)');
    expect(rule('aura').steps.at(-1)).toEqual({ type: 'branch', condition: { expr: 'event.damage.markedHp == 0 && event.damage.markedHpWithout > 0' },
      then: [{ type: 'removeEffect', key: 'Aura' }] });
    // endEffect, then endEffectIfNoHp, as v1 applies them.
    expect(rule('ward').steps.slice(-2).map(step => step.type)).toEqual(['removeEffect', 'branch']);
  });

  it('rejects what v1 never stores', () => {
    const fail = (option: Record<string, unknown>) => {
      try { convert({ mitigation: [{ id: 'a', label: 'A', ...option }] }); } catch (error) {
        return (error as { diagnostics: unknown[] }).diagnostics[0];
      }
      return undefined;
    };
    expect(fail({ reduce: 1, storeRoll: CHARGE })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/storeRoll' });
    expect(fail({ reduce: 1, storeHalvedDamage: BANK })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/storeHalvedDamage' });
    expect(fail({ roll: { sides: 4 }, storeRoll: { ...CHARGE, die: { dice: '1d6' } } })).toMatchObject({ code: 'v1-unsupported' });
  });

  it('resolves every converting field exactly like v1 over randomized damage, sheets, held effects and dice', () => {
    expect(compare('Ward', FIELDS, 'classes', 1, 120, HELD)).toBeGreaterThan(150);
  }, 120_000);

  it('resolves Sparkleweave and Claws of Yifang exactly like v1', () => {
    for (const [category, id, seed] of [['armor', 'sparkleweave', 11], ['weapons', 'claws-of-yifang', 12]] as const) {
      const v1 = entryOf(v1CatalogText(category), id);
      expect(compare(v1.name, v1.automation!, category, seed, 40, []), id).toBeGreaterThan(40);
    }
  }, 120_000);

  it('ships Sparkleweave, Claws of Yifang and Shield Aura as v2', () => {
    for (const [category, id] of [['armor', 'sparkleweave'], ['weapons', 'claws-of-yifang'], ['domain-cards', 'shield-aura']] as const) {
      const automation = entryOf(liveCatalogText(category), id).automation!;
      expect(Object.hasOwn(automation, 'rules'), id).toBe(true);
      expect(JSON.stringify(automation)).not.toContain('"mitigation"');
    }
  });

  it('resolves Shield Aura\'s held effect exactly like v1\'s, several hits in a row', () => {
    const v1 = walk<EffectDef>(entryOf(v1CatalogText('domain-cards'), 'shield-aura'), item => Array.isArray(item.mitigation) && typeof item.kind === 'string')[0];
    const v2 = walk<Effect>(entryOf(liveCatalogText('domain-cards'), 'shield-aura'), item => item.key === 'Shield Aura' && typeof item.stacking === 'string')[0];
    let applied = 0, ended = 0;
    for (let run = 0; run < 60; run++) {
      const [c1, c2] = [1, 2].map(version => {
        const c = baseSheet(random(500 + run));
        c.armorTrack.slots = 6; c.armorTrack.on = 0;
        if (version === 1) addEffect(c, structuredClone(v1), 'Shield Aura');
        else c.effects.push(v2Instance(v2, 'Shield Aura', `aura-${run}`));
        expect(syncAutomationState(c)).toBeUndefined();
        syncResources(c);
        return c;
      });
      applied += hits('Shield Aura', c1, c2, 500, run, 4);
      if (!c1.effects.length) ended++;
    }
    expect(applied).toBeGreaterThan(60);
    // Some runs end the aura (an Armor Slot keeps every HP unmarked), others keep it.
    expect(ended).toBeGreaterThan(5);
    expect(ended).toBeLessThan(60);
  }, 120_000);

  it('resolves a DM effect with mitigation presets exactly like its v1 instance (the host creates it as v2 since L3)', () => {
    const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/dm-custom-effects.json', import.meta.url), 'utf8')) as {
      cases: { name: string; v1: Record<string, unknown>; v2: Record<string, unknown> | null }[] };
    let applied = 0;
    for (const entry of fixture.cases.filter(item => item.v2 && JSON.stringify(item.v1).includes('"mitigation"'))) {
      for (let run = 0; run < 25; run++) {
        const [c1, c2] = [entry.v1, entry.v2!].map(instance => {
          const c = baseSheet(random(700 + run));
          c.effects.push(structuredClone(instance) as never);
          expect(syncAutomationState(c)).toBeUndefined();
          syncResources(c);
          return c;
        });
        applied += hits(entry.name, c1, c2, 700, run, 3);
      }
    }
    expect(applied).toBeGreaterThan(60);
  }, 120_000);

  it('offers the stored value on the next magic damage roll, as v1\'s stored option', async () => {
    const v1 = entryOf(v1CatalogText('armor'), 'sparkleweave');
    const [c1, c2] = [v1.automation!, convert(v1.automation!, 'armor')].map(automation => {
      const c = sheet('Sparkleweave', automation, random(3), 'armor', []);
      const [option] = availableMitigations(c);
      const r = computeDamage(c, [option], { damage: 12, type: 'magic', armor: false, selected: new Set([option.id]), rolls: {} }, () => 6);
      expect(r.error).toBeNull();
      expect(applyDamage(c, r, 'magic', () => 6)).toContain('Sparkleweave: Capacitor: stored +6 for your next magic damage roll.');
      return c;
    });
    expect(state(c2)).toEqual(state(c1));
    for (const tags of [['damage', 'magic', 'magicdamage'], ['damage', 'physicaldamage']]) {
      const { v1: options1, v2: options2 } = await storedOptions(c1, c2, 'Sparkleweave: Capacitor', tags);
      expect(options2, tags.join()).toEqual(options1);
      expect(options1.length, tags.join()).toBe(tags.includes('magic') ? 1 : 0);
    }
  });

  it('adds Channeling\'s halved damage to the value already stored, as v1', () => {
    const v1 = entryOf(v1CatalogText('weapons'), 'claws-of-yifang');
    const reports = [v1.automation!, convert(v1.automation!, 'weapons')].map(automation => {
      const c = sheet('Claws of Yifang', automation, random(4), 'weapon', []);
      c.stress.on = 0;
      const lines: string[] = [];
      for (const damage of [9, 6]) {
        const [option] = availableMitigations(c);
        const r = computeDamage(c, [option], { damage, type: 'magic', armor: false, selected: new Set([option.id]), rolls: {} }, () => 1);
        expect(r.error).toBeNull();
        lines.push(applyDamage(c, r, 'magic', () => 1)!);
      }
      return { lines, state: state(c), problems: sheetSources(c).problems };
    });
    expect(reports[1]).toEqual(reports[0]);
    expect(reports[0].lines[1]).toContain('Claws of Yifang: Channeling: stored 3 damage (7 total) for the next damage roll with Claws of Yifang.');
    expect(reports[1].problems).toEqual([]);
  });

  it('keeps the amount a v1 effect stored when the data migration converts it (params.stored), so the next store adds to it', () => {
    const v1 = entryOf(v1CatalogText('weapons'), 'claws-of-yifang');
    const hit = (c: CharacterSheet, damage: number) => {
      const [option] = availableMitigations(c);
      const r = computeDamage(c, [option], { damage, type: 'magic', armor: false, selected: new Set([option.id]), rolls: {} }, () => 1);
      expect(r.error).toBeNull();
      return applyDamage(c, r, 'magic', () => 1)!;
    };
    // v1 stored 4 damage before the upgrade; the migration converts the held instance, then the converted Claws store 3 more.
    const c1 = sheet('Claws of Yifang', v1.automation!, random(6), 'weapon', []);
    c1.stress.on = 0;
    hit(c1, 9);
    const held = c1.effects.find(e => e.name === 'Claws of Yifang: Channeling')!;
    const migrated = convertV1EffectInstance(structuredClone(held)) as unknown as CharacterSheet['effects'][number] & { params?: Record<string, unknown> };
    expect(migrated.params).toEqual({ stored: 4 });
    const c2 = sheet('Claws of Yifang', convert(v1.automation!, 'weapons'), random(6), 'weapon', []);
    c2.stress.on = 0;
    c2.effects.push(migrated);
    expect(syncAutomationState(c2)).toBeUndefined();
    expect(hit(c2, 6)).toContain('Claws of Yifang: Channeling: stored 3 damage (7 total) for the next damage roll with Claws of Yifang.');
    expect(hit(c1, 6)).toContain('Claws of Yifang: Channeling: stored 3 damage (7 total) for the next damage roll with Claws of Yifang.');
    // c1 took both hits, c2 only the second: the stored effects match.
    expect(state(c2).effects).toEqual(state(c1).effects);
    expect(sheetSources(c2).problems).toEqual([]);
    // An effect without a stored option gets no bindings.
    expect((convertV1EffectInstance({ id: 'x', name: 'Plain', kind: 'buff', until: 'manual' }) as { params?: unknown }).params).toBeUndefined();
  });
});
