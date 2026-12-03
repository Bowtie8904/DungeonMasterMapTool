// Task L2a: stored rolls and effect-coupled mitigation options of automation v2 sources. Every converting L2a field and every
// catalog option that converts with them is resolved through v1's real code (`computeDamage`/`applyDamage` with the v1 option)
// and through its converted `damage.before` rule, over randomized damage, sheets, held effects, dice and selections: the
// arithmetic, the dice the dialog rolls and shows, blockers, costs, the applied, stored and ended effects, pools and the report
// must match. The host half is MitigationRulesTest (the host reads none of these fields, as v1's host).
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import type { Automation as V2Automation, Category } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { availableRollOptions, derivedStats, syncResources, type Automation, type EffectDef } from './engine';
import { sheetRollEvent } from './sheet-roll-event';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { rollOptionViews } from '../automation-v2/surfaces';

const convert = (automation: unknown, category: Category = 'classes') =>
  convertV1Automation(structuredClone(automation), category, '/automation') as unknown as V2Automation;

const STORED: EffectDef = { name: 'Capacitor charge', kind: 'buff', until: 'manual', text: 'Add the {stored} result.',
  rollOptions: [{ id: 'stored', label: 'Capacitor: stored', roll: 'damage', value: 0, magicOnly: true, defaultOn: true,
    endEffect: 'Capacitor charge' } as never] };

/** Every converting L2a field, in combinations v1 resolves in different stages. */
const FIELDS: Automation = {
  uses: { max: 3, per: 'rest' },
  resources: [{ id: 'stored_damage', label: 'Stored damage', initial: 0 }],
  mitigation: [
    { id: 'shell', label: 'Shell', requiresEffect: 'Shell', halve: true, when: { type: 'physical' }, defaultOn: true },
    { id: 'form', label: 'Form', excludesEffect: 'Form', when: { markingHp: true }, cost: { stress: 1 },
      effect: { name: 'Form', kind: 'buff', until: 'rest', text: 'In {form}.', modifiers: [{ stat: 'evasion', value: 1 }] } },
    { id: 'backup', label: 'Backup', requiresEffect: 'Contacts', endEffect: 'Contacts', when: { markingHp: true }, markedHpOnly: true, hp: -1 },
    { id: 'resilient', label: 'Resilient', passive: true, when: { lastArmor: true }, roll: { sides: 6, success: 4 }, saveArmor: 1 },
    { id: 'earth', label: 'Earth', when: { markingHp: true }, hp: -1, markedHpOnly: true, roll: { count: 'hp', sides: 6, success: 4, each: true } },
    { id: 'shrug', label: 'Shrug', severity: 1, roll: { count: '@proficiency', sides: 6, success: 5, each: false }, cost: { stress: 1 },
      followUp: { dice: '1d6', text: 'on 3 or lower, vault {it}' } },
    { id: 'capacitor', label: 'Capacitor', when: { type: 'magic' }, roll: { sides: 8 }, uses: 'source' },
    { id: 'divert', label: 'Divert', negate: true, storeDamage: 'stored_damage', followUp: { dice: '2d12+1', text: 'Duality Dice' } },
    { id: 'vitreous', label: 'Vitreous', when: { severity: ['severe', 'massive'] }, negate: true, cost: { armor: 2 },
      effect: { name: 'Cracked', kind: 'debuff', until: 'manual', modifiers: [{ stat: 'thresholds', value: -5 }] } },
    { id: 'dice', label: 'Dice', roll: { count: 2, sides: 4, each: true }, reduce: 1, endEffect: 'Form' },
    { id: 'quantityOnce', label: 'Quantity once', roll: { count: 'quantity', sides: 4 }, passive: true, when: { type: 'magic' } },
    { id: 'noHp', label: 'No HP', roll: { count: '@hp', sides: 4 }, passive: true },
  ],
};

/** The names the options above require, exclude, apply or end, held at random before the damage. */
const HELD = ['Shell', 'Form', 'Contacts', 'Cracked'];

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/**
 * Dice for both resolutions: one seeded face per die, so v1's single `2d12` call and v2's two `1d12` calls of a follow-up give the
 * same total and leave the sequence in the same place.
 */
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

type Slot = 'feature' | 'heritage' | 'armor' | 'weapon' | 'card' | 'item';
const SLOTS: Record<Category, Slot> = { ancestries: 'heritage', communities: 'heritage', classes: 'feature', transformations: 'feature',
  armor: 'armor', weapons: 'weapon', 'domain-cards': 'card', items: 'item', consumables: 'item' };

function mount(c: CharacterSheet, slot: Slot, name: string, automation: Automation): void {
  switch (slot) {
    case 'feature': c.features.push({ source: 'test', name, text: '', automation }); break;
    case 'heritage': c.heritage.push({ source: 'test', name, text: '', automation }); break;
    case 'armor': c.activeArmor = { name, score: 3, major: 5, severe: 11, tier: 1, automation } as never; break;
    case 'weapon': c.activeWeapons = [{ name, slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Far', damage: 'd6', hands: 2, tier: 1,
      automation } as never]; break;
    case 'card': c.loadout.push({ level: 1, domain: 'Blade', type: 'Ability', name, text: '', recall: 0, automation } as never); break;
    case 'item': c.inventory.push({ name, type: 'gear', qty: 2, automation } as never); break;
  }
}

function sheet(name: string, automation: unknown, next: (n: number) => number, slot: Slot, held: readonly string[]): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.activeWeapons = [];
  c.level = 1 + next(10);
  c.proficiency.on = 1 + next(3);
  c.hp.slots = 4 + next(4); c.hp.on = next(c.hp.slots + 1);
  c.stress.slots = 6; c.stress.on = next(7);
  c.hope.slots = 6; c.hope.on = next(7);
  c.armorTrack.slots = next(7); c.armorTrack.on = next(c.armorTrack.slots + 1);
  held.forEach((effect, i) => { if (next(2)) c.effects.push({ id: `held-${i}`, name: effect, kind: 'buff', until: 'manual', modifiers: [] } as never); });
  mount(c, slot, name, structuredClone(automation) as Automation);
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
    // The dice the dialog keeps and shows for each option.
    used: Object.entries(r.used).map(([id, faces]) => [at(id), faces]).sort(),
  };
}

/** What an applied or ended effect leaves on the sheet, whichever version holds it. */
function effects(c: CharacterSheet) {
  return c.effects.map(e => ({ name: e.name, kind: e.kind, until: e.until, text: e.text, source: e.source }));
}

const state = (c: CharacterSheet) => {
  const d = derivedStats(c);
  return { hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on, resources: c.resources, effects: effects(c),
    evasion: d.evasion, major: d.major, severe: d.severe };
};

/** Every v2 source of the sheet, applied effects included, can run (an applied instance must be a valid v2 source). */
const runnable = (c: CharacterSheet) => sheetSources(c).problems;

function compare(name: string, v1: Automation, category: Category, seed: number, runs: number, held: readonly string[]): number {
  const v2 = convert(v1, category);
  const slot = SLOTS[category];
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const c1 = sheet(name, v1, random(seed * 1000 + run), slot, held), c2 = sheet(name, v2, random(seed * 1000 + run), slot, held);
    const o1 = availableMitigations(c1), o2 = availableMitigations(c2);
    // A required effect that is not held hides the option in both.
    expect(o2.map(m => [m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description]), name)
      .toEqual(o1.map(m => [m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description]));
    expect(o2.every(m => !m.v2?.problem), `${name}: ${o2.map(m => m.v2?.problem).join('; ')}`).toBe(true);
    const next = random(seed * 7919 + run);
    for (let attempt = 0; attempt < 3; attempt++) {
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const picks = o1.map(() => next(2) === 0);
      const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4) };
      const i1: DamageInput = { ...base, selected: new Set(o1.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
      const i2: DamageInput = { ...base, selected: new Set(o2.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
      for (const [i, m] of o1.entries())
        expect(mitigationBlocker(c2, o2[i], type, base.damage), `${name} ${m.option.id} blocker`).toBe(mitigationBlocker(c1, m, type, base.damage));
      const roll = seed * 31 + run * 7 + attempt;
      const d1 = dice(roll), d2 = dice(roll);
      const r1 = computeDamage(c1, o1, i1, d1), r2 = computeDamage(c2, o2, i2, d2);
      expect(normalized(r2, o2.map(m => m.id)), `${name} run ${run}/${attempt} ${JSON.stringify(base)}`)
        .toEqual(normalized(r1, o1.map(m => m.id)));
      if (r1.error || base.damage <= 0) continue;
      const s1 = applyDamage(c1, r1, type, d1), s2 = applyDamage(c2, r2, type, d2);
      expect(s2, `${name} report`).toBe(s1);
      expect(state(c2), `${name} sheet`).toEqual(state(c1));
      expect(runnable(c2), `${name} sources`).toEqual([]);
      applied++;
      // Applied and ended effects, and spent uses, change what the next resolution offers in the same way.
      const after1 = availableMitigations(c1), after2 = availableMitigations(c2);
      expect(after2.map(m => [m.option.label, mitigationBlocker(c2, m, type, base.damage)]), `${name} after applying`)
        .toEqual(after1.map(m => [m.option.label, mitigationBlocker(c1, m, type, base.damage)]));
    }
  }
  return applied;
}

type Holder = { id?: string; name: string; automation?: Automation; features?: Holder[] };
const L2A = ['roll', 'storeDamage', 'effect', 'endEffect', 'requiresEffect', 'excludesEffect', 'followUp'];

/** Catalog sources with an L2a field whose v1 mitigation converts (the rewrite now ships them as v2), with the effects they name. */
function catalogSources(): { name: string; category: Category; automation: Automation; held: string[] }[] {
  const out: { name: string; category: Category; automation: Automation; held: string[] }[] = [];
  for (const category of ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'] as Category[])
    for (const entry of JSON.parse(v1CatalogText(category)).entries as Holder[])
      for (const { name, automation } of [entry, ...entry.features ?? []]) {
        const options = [...automation?.mitigation ?? [], ...automation?.conditionalMitigation ?? []];
        if (!options.some(option => L2A.some(field => Object.hasOwn(option, field)))) continue;
        try { convert(automation, category); } catch (error) {
          if (error instanceof CatalogValidationError) continue;
          throw error;
        }
        const held = options.flatMap(option => [option.requiresEffect, option.excludesEffect, option.endEffect, option.effect?.name]
          .filter((item): item is string => typeof item === 'string'));
        out.push({ name, category, automation: automation!, held: [...new Set(held)] });
      }
  return out;
}

describe('L2a mitigation: stored rolls and effect-coupled options resolve like their v1 options', () => {
  it('converts the L2a fields into a rule condition, dice and consequence steps in v1\'s order', () => {
    const rules = convert(FIELDS).rules;
    const rule = (id: string) => rules.find(item => item.id === `mitigation-${id}`)!;
    expect(rule('shell').condition).toEqual({ expr: 'hasEffect("Shell")' });
    expect(rule('form').steps[0]).toEqual({ type: 'require', when: { expr: '!hasEffect("Form")' }, unavailable: 'Effect is already active' });
    expect(rule('form').steps.at(-1)).toMatchObject({ type: 'applyEffect', effect: { key: 'Form', name: 'Form', duration: 'rest', stacking: 'replaceKey' } });
    expect(rule('backup').steps.at(-1)).toEqual({ type: 'removeEffect', key: 'Contacts' });
    expect(rule('earth').steps).toContainEqual({ type: 'damageDice', dice: { count: { expr: 'event.damage.markedHp' }, sides: 6 }, success: 4, each: true });
    expect(rule('shrug').steps.slice(-2)).toEqual([
      { type: 'roll', dice: { count: 1, sides: 6 }, as: 'followUp' },
      { type: 'report', text: 'Shrug: rolled {total} (on 3 or lower, vault {{it}})', values: { total: { expr: 'results.followUp.total' } } }]);
    expect(rule('quantityOnce').steps).toContainEqual({ type: 'damageDice', dice: { count: 1, sides: 4 } });
    expect(rule('noHp').steps).toContainEqual({ type: 'damageDice', dice: { count: 0, sides: 4 } });
    expect(rule('capacitor').steps).toEqual([{ type: 'use', counter: 'source' },
      { type: 'require', when: { expr: 'event.damage.type == "magic"' }, unavailable: 'Magic damage only' },
      { type: 'damageDice', dice: { count: 1, sides: 8 } }]);
    expect(rule('divert').steps.slice(1, 3)).toEqual([
      { type: 'change', resource: { resource: 'stored_damage' }, operation: 'gain', amount: { expr: 'event.damage.amount' } },
      { type: 'report', text: 'Divert: stored {stored} damage ({total} total).',
        values: { stored: { expr: 'event.damage.amount' }, total: { expr: 'resources["stored_damage"]' } } }]);
  });

  it('rejects what v1 resolves in a way the declarations cannot keep', () => {
    const fail = (option: Record<string, unknown>, resources?: unknown[]) => {
      try { convert({ ...resources && { resources }, mitigation: [{ id: 'a', label: 'A', ...option }] }); } catch (error) {
        return (error as CatalogValidationError).diagnostics[0];
      }
      return undefined;
    };
    // An applied effect whose rules read its application-time die (a held instance cannot read params yet).
    expect(fail({ negate: true, effect: { name: 'Die', kind: 'buff', die: { dice: '1d6' }, rollOptions: [{ id: 'd', label: 'D', roll: 'damage', dice: '@die' }] } }))
      .toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/effect/die' });
    // v1 never clamps a stored-damage pool, so it must be declared here without a maximum.
    expect(fail({ negate: true, storeDamage: 'pool' })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/storeDamage' });
    expect(fail({ negate: true, storeDamage: 'pool' }, [{ id: 'pool', label: 'Pool', initial: 0, max: 9 }])).toMatchObject({ code: 'v1-unsupported' });
    expect(fail({ roll: { sides: 1 } })).toMatchObject({ code: 'v1-bounds', path: '/automation/mitigation/0/roll/sides' });
    // Not delivered by L2a (see the inventory): the counterfactual end, effect preservation, and stored rolls and halved damage.
    expect(fail({ endEffectIfNoHp: 'X' })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/endEffectIfNoHp' });
    expect(fail({ preserveEffect: 'X' })).toMatchObject({ code: 'v1-unsupported' });
    expect(fail({ preserveAfterIncomingDamage: 'X' })).toMatchObject({ code: 'v1-unsupported' });
    expect(fail({ roll: { sides: 8 }, storeRoll: STORED })).toMatchObject({ code: 'v1-unsupported', path: '/automation/mitigation/0/storeRoll' });
    expect(fail({ halve: true, storeHalvedDamage: STORED })).toMatchObject({ code: 'v1-unsupported' });
  });

  it('resolves every converting field exactly like v1 over randomized damage, sheets, held effects and dice', () => {
    expect(compare('Ward', FIELDS, 'classes', 1, 150, HELD)).toBeGreaterThan(80);
  }, 120_000);

  it('resolves every converting catalog option exactly like v1', () => {
    const sources = catalogSources();
    // Galapa, Harrowbone, Circle-Forged Dreadplate, Resonant Harness, Primal Origin, Syndicate, Shrug It Off, Lightning Scarab,
    // Witherroot Charm and the Werewolf.
    expect(sources.length).toBeGreaterThanOrEqual(10);
    sources.forEach(({ name, automation, category, held }, i) => {
      expect(compare(name, automation, category, 100 + i, 30, held), name).toBeGreaterThan(0);
    });
  }, 120_000);

  it('ships every entry whose mitigation converts with L2a fields as v2', () => {
    // Resonant Harness and Witherroot Charm ship as v2 too since task RD1 lists their downtime moves in the rest dialog.
    for (const id of ['galapa', 'harrowbone-armor', 'resonant-harness', 'witherroot-charm', 'circle-forged-dreadplate', 'sorcerer-primal-origin-mastery',
      'rogue-syndicate-mastery', 'shrug-it-off', 'lightning-scarab', 'werewolf']) {
      const category = ['ancestries', 'armor', 'classes', 'domain-cards', 'items', 'transformations']
        .find(name => (JSON.parse(liveCatalogText(name)).entries as Holder[]).some(entry => entry.id === id))!;
      const entry = (JSON.parse(liveCatalogText(category)).entries as Holder[]).find(item => item.id === id)!;
      const automations = [entry, ...entry.features ?? []].map(holder => holder.automation).filter(Boolean);
      expect(automations.some(a => Object.hasOwn(a!, 'rules') && JSON.stringify(a).includes('damage.before')), id).toBe(true);
      expect(JSON.stringify(automations).includes('"mitigation"'), id).toBe(false);
    }
  });

  it('offers an applied effect\'s roll options on the next roll, as v1\'s applied effect', async () => {
    // Witherroot Charm's Psychic Residue: disadvantage on Presence Reaction Rolls.
    const residue: Automation = { mitigation: [{ id: 'psychic', label: 'Psychic', negate: true, effect: { name: 'Psychic Residue',
      kind: 'debuff', until: 'manual', text: 'Disadvantage.', rollOptions: [{ id: 'residue', label: 'Psychic Residue', roll: 'reaction',
        advantage: 'disadvantage' } as never] } }] };
    const sheets = [residue, convert(residue)].map(automation => {
      const c = sheet('Charm', automation, random(5), 'feature', []);
      const [option] = availableMitigations(c);
      const r = computeDamage(c, [option], { damage: 9, type: 'magic', armor: false, selected: new Set([option.id]) }, () => 1);
      expect(applyDamage(c, r, 'magic', () => 1)).toBeTruthy();
      return c;
    });
    const [c1, c2] = sheets;
    expect(effects(c2)).toEqual(effects(c1));
    expect(runnable(c2)).toEqual([]);
    for (const tags of [['reaction', 'trait:Presence'], ['action', 'trait:Presence']]) {
      const v1 = availableRollOptions(c1, tags).filter(option => option.source === 'Psychic Residue').map(option => option.option.label);
      const event = sheetRollEvent(c2, { tags });
      const { sources } = sheetSources(c2);
      const views = (await rollOptionViews(sheetContext(c2, { sources }), sources, event.roll, event.meta, () => ({ actor: c2.name })))
        .filter(view => view.name === 'Psychic Residue').map(view => view.text);
      expect(views, tags.join()).toEqual(v1);
      expect(v1.length, tags.join()).toBe(tags.includes('reaction') ? 1 : 0);
    }
  });

  it('binds the dice the resolution counted for a rule\'s consequences (damageDice as)', () => {
    const v2 = convert({ mitigation: [{ id: 'a', label: 'A', roll: { count: 2, sides: 4 } }] });
    const rule = v2.rules[0];
    (rule.steps[0] as { as?: string }).as = 'dice';
    rule.steps.push({ type: 'report', text: 'Rolled {faces}, total {total}.', values: { faces: { expr: 'results.dice.faces' },
      total: { expr: 'results.dice.total' } } });
    const c = sheet('Dice', v2, random(13), 'feature', []);
    const [option] = availableMitigations(c);
    const roll = dice(17);
    const r = computeDamage(c, [option], { damage: 20, type: 'physical', armor: false, selected: new Set([option.id]), rolls: {} }, roll);
    expect(r.error).toBeNull();
    const faces = r.used[option.id];
    expect(faces).toHaveLength(2);
    expect(applyDamage(c, r, 'physical', roll)).toContain(`Rolled ${faces.join(', ')}, total ${faces[0] + faces[1]}.`);
  });

  it('keeps a DM-managed or permanent effect an ended effect names (the host refuses a player save that removes either)', () => {
    const v2 = convert({ mitigation: [{ id: 'backup', label: 'Backup', negate: true, passive: true, endEffect: 'Contacts' }] });
    const c = sheet('Backup', v2, random(21), 'feature', []);
    c.effects.push({ id: 'dm', name: 'Contacts', kind: 'buff', until: 'manual', modifiers: [], dmManaged: true } as never,
      { id: 'kept', name: 'Contacts', kind: 'buff', until: 'permanent', modifiers: [] } as never,
      { id: 'own', name: 'Contacts', kind: 'buff', until: 'manual', modifiers: [] } as never);
    const [option] = availableMitigations(c);
    const r = computeDamage(c, [option], { damage: 5, type: 'physical', armor: false, selected: new Set() }, () => 1);
    expect(applyDamage(c, r, 'physical', () => 1)).toBeTruthy();
    expect(c.effects.map(e => e.id)).toEqual(['dm', 'kept']);
  });

  it('lists a rule step the damage resolution cannot read as the option\'s problem instead of skipping it', () => {
    const next = random(7);
    const v2 = convert({ mitigation: [{ id: 'a', label: 'A', reduce: 1 }] });
    v2.rules[0].steps.push({ type: 'chatRoll', dice: { count: 1, sides: 6 }, label: 'Odd' });
    const c = sheet('Odd', v2, next, 'feature', []);
    const [option] = availableMitigations(c);
    expect(option.v2?.problem).toBe('A: A: the damage resolution cannot apply a chatRoll step');
    expect(mitigationBlocker(c, option, 'physical', 5)).toBe(option.v2?.problem);
  });

  it('shows a consequence that cannot be evaluated before anything is applied', () => {
    const next = random(9);
    const v2 = convert({ mitigation: [{ id: 'a', label: 'A', reduce: 1, followUp: { dice: '1d4', text: 'x' } }] });
    const report = v2.rules[0].steps.at(-1) as { values: Record<string, unknown> };
    report.values.total = { expr: 'actor.level / (actor.level - actor.level)' };
    const c = sheet('Failing', v2, next, 'feature', []);
    const [option] = availableMitigations(c);
    const before = structuredClone(c);
    const r = computeDamage(c, [option], { damage: 5, type: 'physical', armor: false, selected: new Set([option.id]) }, () => 1);
    expect(r.error).toMatch(/^A: .*zero/i);
    expect(c).toEqual(before);
  });
});
