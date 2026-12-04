// Stored rolls and effect-coupled mitigation options of automation sources. The option fields (FIXTURES.fields) and the catalog
// sources that use them (FIXTURES.catalog) are resolved through their `damage.before` rules over randomized damage, sheets, held
// effects, dice and selections: the arithmetic, the dice the dialog rolls and shows, blockers, costs, the applied, stored and ended
// effects, pools and the report are pinned as a digest of the outcomes (DIGEST). The host half is MitigationRulesTest (the host
// reads none of these fields).
import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import type { Automation, Category } from '../automation/schema';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, mitigationBlocker, type DamageInput, type DamageResult } from './damage';
import { derivedStats, syncResources } from './engine';
import { sheetRollEvent } from './sheet-roll-event';
import { sheetContext, sheetSources } from './automation/dispatch';
import { rollOptionViews } from './automation/surfaces';

import FIXTURES from '../test-support/fixtures/daggerheart/mitigation-stored-rolls-and-effects.json';

/** A fresh copy of a fixture automation. */
const copy = (automation: unknown) => structuredClone(automation) as Automation;

/**
 * Every stored-roll and effect-coupled option field, in combinations resolved in different stages: an option that needs the Shell
 * effect, one applying Form unless held, one ending Contacts, dice with success counts, a stored-damage pool with a follow-up roll,
 * a Cracked debuff, dice ending Form and dice counts read from the quantity and the HP.
 */
const FIELDS = FIXTURES.fields;

/** The names the options above require, exclude, apply or end, held at random before the damage. */
const HELD = ['Shell', 'Form', 'Contacts', 'Cracked'];

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/**
 * Seeded dice: one face per die, so a `2d12` and two `1d12` calls of a follow-up give the same total and leave the sequence in
 * the same place.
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
  held.forEach((effect, i) => { if (next(2)) c.effects.push({ id: `held-${i}`, name: effect, kind: 'buff', until: 'manual' } as never); });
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

/** What an applied or ended effect leaves on the sheet. */
function effects(c: CharacterSheet) {
  return c.effects.map(e => ({ name: e.name, kind: e.kind, until: e.until, text: e.text, source: e.source }));
}

const state = (c: CharacterSheet) => {
  const d = derivedStats(c);
  return { hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on, resources: c.resources, effects: effects(c),
    evasion: d.evasion, major: d.major, severe: d.severe };
};

/** Every automation source of the sheet, applied effects included, can run (an applied instance must be a valid source). */
const runnable = (c: CharacterSheet) => sheetSources(c).problems;

/** Resolves the options of `v2`, collecting into `outcomes` the rows, blockers, resolution, report, sheet and the next offers. */
function compare(name: string, v2: unknown, category: Category, seed: number, runs: number, held: readonly string[], outcomes: unknown[]): number {
  const slot = SLOTS[category];
  let applied = 0;
  for (let run = 0; run < runs; run++) {
    const c2 = sheet(name, v2, random(seed * 1000 + run), slot, held);
    const o2 = availableMitigations(c2);
    // A required effect that is not held hides the option.
    outcomes.push(o2.map(m => [m.option.label, !!m.option.passive, !!m.option.defaultOn, m.option.description]));
    expect(o2.every(m => !m.v2?.problem), `${name}: ${o2.map(m => m.v2?.problem).join('; ')}`).toBe(true);
    const next = random(seed * 7919 + run);
    for (let attempt = 0; attempt < 3; attempt++) {
      const type = next(2) ? 'magic' as const : 'physical' as const;
      const picks = o2.map(() => next(2) === 0);
      const base = { damage: next(31), type, armor: next(2) === 1, armorCount: 1 + next(4) };
      const i2: DamageInput = { ...base, selected: new Set(o2.filter((_, i) => picks[i]).map(m => m.id)), rolls: {} };
      outcomes.push(o2.map(m => mitigationBlocker(c2, m, type, base.damage)));
      const d2 = dice(seed * 31 + run * 7 + attempt);
      const r2 = computeDamage(c2, o2, i2, d2);
      outcomes.push(normalized(r2, o2.map(m => m.id)));
      if (r2.error || base.damage <= 0) continue;
      outcomes.push(applyDamage(c2, r2, type, d2), state(c2));
      expect(runnable(c2), `${name} sources`).toEqual([]);
      applied++;
      // Applied and ended effects, and spent uses, change what the next resolution offers.
      outcomes.push(availableMitigations(c2).map(m => [m.option.label, mitigationBlocker(c2, m, type, base.damage)]));
    }
  }
  return applied;
}

/** The effect the Psychic option applies. */
const RESIDUE = [{ name: 'Psychic Residue', kind: 'debuff', until: 'manual', text: 'Disadvantage.', source: 'Charm' }];
const digest = (outcomes: unknown[]) => createHash('sha256').update(JSON.stringify(outcomes)).digest('hex');
/** The digests of the outcomes. */
const DIGEST = {
  fields: 'a3c8dad5b19e921cb429845b448030cf20c44d007ecc557d5a4823c160f0f9e3',
  catalog: '3287366a836a323481d339b53b27da5a46220794311574336f08a92cac61ff53',
};

type Holder = { id?: string; name: string; automation?: Automation; features?: Holder[] };

/** Catalog sources with a stored-roll or effect-coupled option, with the effects they name (held at random). */
const catalogSources = () => FIXTURES.catalog as Array<{ name: string; category: Category; automation: unknown; held: string[] }>;

describe('stored rolls and effect-coupled mitigation options', () => {
  it('resolves every option field over randomized damage, sheets, held effects and dice', () => {
    const outcomes: unknown[] = [];
    expect(compare('Ward', FIELDS, 'classes', 1, 150, HELD, outcomes)).toBeGreaterThan(80);
    expect(digest(outcomes)).toBe(DIGEST.fields);
  }, 120_000);

  it('resolves every catalog option with these fields', () => {
    const sources = catalogSources();
    // Galapa, Harrowbone, Circle-Forged Dreadplate, Resonant Harness, Primal Origin, Syndicate, Shrug It Off, Lightning Scarab,
    // Witherroot Charm and the Werewolf.
    expect(sources.length).toBeGreaterThanOrEqual(10);
    const outcomes: unknown[] = [];
    sources.forEach(({ name, automation, category, held }, i) => {
      expect(compare(name, automation, category, 100 + i, 30, held, outcomes), name).toBeGreaterThan(0);
    });
    expect(digest(outcomes)).toBe(DIGEST.catalog);
  }, 120_000);

  it('ships every entry with these option fields as v2', () => {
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

  it('offers an applied effect\'s roll options on the next roll', async () => {
    // Witherroot Charm's Psychic Residue: disadvantage on Presence Reaction Rolls.
    const c2 = sheet('Charm', copy(FIXTURES.residue), random(5), 'feature', []);
    const [option] = availableMitigations(c2);
    const r = computeDamage(c2, [option], { damage: 9, type: 'magic', armor: false, selected: new Set([option.id]) }, () => 1);
    expect(applyDamage(c2, r, 'magic', () => 1)).toBeTruthy();
    expect(effects(c2)).toEqual(RESIDUE);
    expect(runnable(c2)).toEqual([]);
    // The residue's option is offered on the Presence reaction only.
    for (const tags of [['reaction', 'trait:Presence'], ['action', 'trait:Presence']]) {
      const expected = tags.includes('reaction') ? ['Psychic Residue'] : [];
      const event = sheetRollEvent(c2, { tags });
      const { sources } = sheetSources(c2);
      const views = (await rollOptionViews(sheetContext(c2, { sources }), sources, event.roll, event.meta, () => ({ actor: c2.name })))
        .filter(view => view.name === 'Psychic Residue').map(view => view.text);
      expect(views, tags.join()).toEqual(expected);
      expect(expected.length, tags.join()).toBe(tags.includes('reaction') ? 1 : 0);
    }
  });

  it('binds the dice the resolution counted for a rule\'s consequences (damageDice as)', () => {
    const v2 = copy(FIXTURES.twoD4);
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
    const v2 = copy(FIXTURES.backup);
    const c = sheet('Backup', v2, random(21), 'feature', []);
    c.effects.push({ id: 'dm', name: 'Contacts', kind: 'buff', until: 'manual', dmManaged: true } as never,
      { id: 'kept', name: 'Contacts', kind: 'buff', until: 'permanent' } as never,
      { id: 'own', name: 'Contacts', kind: 'buff', until: 'manual' } as never);
    const [option] = availableMitigations(c);
    const r = computeDamage(c, [option], { damage: 5, type: 'physical', armor: false, selected: new Set() }, () => 1);
    expect(applyDamage(c, r, 'physical', () => 1)).toBeTruthy();
    expect(c.effects.map(e => e.id)).toEqual(['dm', 'kept']);
  });

  it('lists a rule step the damage resolution cannot read as the option\'s problem instead of skipping it', () => {
    const next = random(7);
    const v2 = copy(FIXTURES.reduce1);
    v2.rules[0].steps.push({ type: 'chatRoll', dice: { count: 1, sides: 6 }, label: 'Odd' });
    const c = sheet('Odd', v2, next, 'feature', []);
    const [option] = availableMitigations(c);
    expect(option.v2?.problem).toBe('A: A: the damage resolution cannot apply a chatRoll step');
    expect(mitigationBlocker(c, option, 'physical', 5)).toBe(option.v2?.problem);
  });

  it('shows a consequence that cannot be evaluated before anything is applied', () => {
    const next = random(9);
    const v2 = copy(FIXTURES.followUp);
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
