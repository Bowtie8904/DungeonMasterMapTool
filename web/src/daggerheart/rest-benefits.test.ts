import { describe, expect, it } from 'vitest';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived, type RestKind } from './engine';
import { resolveRest, restPassives, restSlots } from './rest';
import { syncAutomationState } from './automation-state';
import { dice, hasRules, liveFiles, lookup, optionsFor, picksFor, sheet, state, type Pick } from '../test-support/rest';
import type { Automation, Rule } from '../automation/schema';
import FIXTURES from '../test-support/fixtures/daggerheart/rest-benefits.json';

// Rest benefit gates and item use (a consumed item, a minimum Hope, the requirement steps) and the move modifiers. The live
// catalog entries are rested and their dialog, report lines and sheet are pinned by snapshot. The gates are checked on hand-built
// v2 sources, each in the state that meets it and the state that does not.

/** Rests the live (v2) sheet with the picks and dice and pins its dialog, report lines and state by snapshot. */
function compare(picks: Pick[], kind: RestKind, moves: string[], options: { switches?: Record<string, boolean>; faces?: number[];
  allies?: boolean[]; setup?: (c: CharacterSheet) => void } = {}) {
  const v2 = sheet(picks, options.setup);
  for (const pick of picks) expect(hasRules(lookup(liveFiles, pick).automation), pick.id).toBe(true);
  const view = { slots: restSlots(v2, kind).map(slot => `${slot.label}: ${slot.moves.map(move => move.label).join(' | ')}`),
    passives: restPassives(v2, kind).map(item => [item.label, item.defaultOn]) };
  const o = optionsFor(v2, kind, options.switches ?? {});
  const slots = restSlots(v2, kind, o).map(slot => slot.label);
  const r2 = resolveRest(v2, kind, picksFor(v2, kind, moves, o, options.allies), o, dice(...options.faces ?? [3, 5, 2]));
  expect({ view, slots, lines: r2.lines, dice: r2.dice, state: state(v2) }).toMatchSnapshot();
  return { v2, r2 };
}

const stability = { slot: 'consumable', category: 'consumables', id: 'potion-of-stability' } as const;
const sap = { slot: 'consumable', category: 'consumables', id: 'sleeping-sap' } as const;
const moss = { slot: 'consumable', category: 'consumables', id: 'sweet-moss' } as const;
const pipeweed = { slot: 'consumable', category: 'consumables', id: 'pipeweed' } as const;
const locket = { slot: 'item', category: 'items', id: 'hopekeeper-locket' } as const;
const soothing = { slot: 'card', category: 'domain-cards', id: 'soothing-speech' } as const;

const TEND = 'Tend to Wounds (1d4+Tier HP)';
const STRESS = 'Clear Stress (1d4+Tier)';
const PREPARE = 'Prepare (alone): gain 1 Hope';
const wounded = (c: CharacterSheet) => { c.hp.on = 4; c.stress.on = 5; c.armorTrack.on = 2; c.hope.on = 3; };

/** The switch labels of a sheet in a rest of `kind`. */
const labelsOf = (c: CharacterSheet, kind: RestKind) => restPassives(c, kind).map(item => item.label);

describe('the live consumable rest benefits (RD2) match their v1 originals', () => {
  it("Potion of Stability adds a move slot and is used up, as v1's", () => {
    for (const kind of ['short', 'long'] as const) {
      const v2 = sheet([stability], wounded);
      const labels = labelsOf(v2, kind);
      expect(labels).toHaveLength(1);
      const [label] = labels;
      // Off: two slots and nothing consumed; on: a third slot, taken, and one potion used.
      compare([stability], kind, ['', ''], { setup: wounded });
      const moves = kind === 'short' ? [TEND, STRESS, PREPARE] : ['Tend to All Wounds (clear all HP)', 'Clear All Stress', PREPARE];
      const { v2: rested, r2 } = compare([stability], kind, moves, { setup: wounded, switches: { [label]: true } });
      expect(rested.inventory.find(item => item.name === 'Potion of Stability')!.qty).toBe(1);
      expect(r2.lines[0]).toBe(`${label.split(': ')[0]}: ${label.split(': ')[1]}: used`);
    }
  });

  it('Sleeping Sap clears all Stress in a long rest only and is used up', () => {
    const before = sheet([sap], wounded);
    expect(labelsOf(before, 'short')).toEqual([]);
    const [label] = labelsOf(before, 'long');
    const { v2 } = compare([sap], 'long', ['', ''], { setup: wounded, switches: { [label]: true } });
    expect(v2.stress.on).toBe(0);
    expect(v2.inventory.find(item => item.name === 'Sleeping Sap')!.qty).toBe(1);
    compare([sap], 'long', ['', ''], { setup: wounded });
    compare([sap], 'short', ['', ''], { setup: wounded });
  });

  it('Sweet Moss clears 1d10 HP or Stress and uses up one moss per switch', () => {
    const fresh = sheet([moss], wounded);
    for (const kind of ['short', 'long'] as const) {
      const labels = labelsOf(fresh, kind);
      expect(labels).toHaveLength(2);
      for (const switches of [{}, { [labels[0]]: true }, { [labels[1]]: true }, { [labels[0]]: true, [labels[1]]: true }]) {
        const { r2 } = compare([moss], kind, ['', ''], { setup: wounded, switches, faces: [4, 7, 2] });
        // The die of a clearing roll carries the track it clears (the rest card shows the recovery).
        for (const die of r2.dice ?? []) expect(die.resource).toBeDefined();
      }
    }
    // Both switches use two moss; one moss cannot pay for two (the rest fails and changes nothing).
    const c = sheet([moss], c => { wounded(c); c.inventory[0].qty = 1; });
    const o = optionsFor(c, 'short', Object.fromEntries(labelsOf(c, 'short').map(label => [label, true])));
    const before = structuredClone(c);
    expect(() => resolveRest(c, 'short', [], o, dice(3))).toThrow();
    expect(state(c)).toEqual(state(before));
  });

  it('Pipeweed adds its bonus to Clear Stress and uses up the pipeweed only with that move, with no line of its own', () => {
    const fresh = sheet([pipeweed], wounded);
    const [label] = labelsOf(fresh, 'short');
    expect(labelsOf(fresh, 'long')).toEqual([]);
    const { v2, r2 } = compare([pipeweed], 'short', [STRESS, ''], { setup: wounded, switches: { [label]: true }, faces: [3] });
    expect(v2.inventory.find(item => item.name === 'Pipeweed')!.qty).toBe(1);
    expect(r2.lines).toHaveLength(1);
    expect(r2.lines[0]).toContain('+1 Pipeweed');
    // Another move leaves the pipeweed alone.
    const other = compare([pipeweed], 'short', [TEND, ''], { setup: wounded, switches: { [label]: true } });
    expect(other.v2.inventory.find(item => item.name === 'Pipeweed')!.qty).toBe(2);
    compare([pipeweed], 'short', [STRESS, TEND], { setup: wounded });
  });
});

describe('the live Hopekeeper Locket (RD2) matches v1', () => {
  it('imbues in a long rest only with the Hope the rest started with, and keeps its zero-Hope action', () => {
    const fresh = sheet([locket], wounded);
    expect(labelsOf(fresh, 'short')).toEqual([]);
    const [label] = labelsOf(fresh, 'long');
    for (const hope of [6, 4, 1]) {
      const setup = (c: CharacterSheet) => { wounded(c); c.hope.on = hope; };
      const { v2, r2 } = compare([locket], 'long', ['', ''], { setup, switches: { [label]: true } });
      expect(v2.hope.on).toBe(hope >= 6 ? 5 : hope);
      expect(r2.lines.some(line => line.includes('requires 6 Hope; skipped.'))).toBe(hope < 6);
      compare([locket], 'long', ['', ''], { setup });
    }
    // The Hope the rest started with counts, not the Hope its moves gain (Prepare gains one before the benefit applies).
    const setup = (c: CharacterSheet) => { wounded(c); c.hope.on = 5; };
    const { v2 } = compare([locket], 'long', [PREPARE, ''], { setup, switches: { [label]: true } });
    expect(v2.hope.on).toBe(6);
  });

  it('offers the switch at 0 Hope and reports the skip', () => {
    const v2 = sheet([locket], c => { wounded(c); c.hope.on = 0; });
    const [label] = labelsOf(v2, 'long');
    const result = resolveRest(v2, 'long', [], optionsFor(v2, 'long', { [label]: true }), dice(2));
    expect(result.lines.join('\n')).toContain('requires 6 Hope; skipped.');
    expect(v2.hope.on).toBe(0);
  });

  it('holds its Imbued resource, its zero-Hope action and its rest benefit', () => {
    const live = lookup(liveFiles, locket);
    const ids = (live.automation as unknown as { rules: Array<{ id: string }> }).rules.map(rule => rule.id);
    expect(ids).toEqual(['resources', 'action-use', 'rest-imbue']);
  });
});

describe('the live Soothing Speech move modifier (RD2) matches v1', () => {
  it('adds its bonus and clears 2 HP only for Tend to Wounds on an ally in a short rest', () => {
    for (const [kind, moves, allies] of [
      ['short', [TEND, ''], [true]], ['short', [TEND, ''], [false]], ['short', [STRESS, TEND], [false, true]],
      ['short', [STRESS, ''], [false]], ['long', ['Tend to All Wounds (clear all HP)', ''], [true]],
    ] as Array<[RestKind, string[], boolean[]]>) {
      const { v2, r2 } = compare([soothing], kind, moves, { setup: wounded, allies, faces: [2] });
      if (kind === 'short' && allies[0] && moves[0] === TEND) {
        expect(r2.lines[0]).toContain('+1 Soothing Speech');
        expect(v2.hp.on).toBe(2);
      }
    }
    // The modifier's line names the source and "Rest move benefit".
    const { r2 } = compare([soothing], 'short', [TEND, ''], { setup: wounded, allies: [true] });
    expect(r2.lines).toContain('Soothing Speech: Rest move benefit: cleared 2 HP');
  });
});

/** A feature (or, for `items`, an inventory item) holding a copy of the hand-built v2 `automation`, and the sheet resting with it. */
function inline(automation: unknown, setup: (c: CharacterSheet) => void = () => undefined, category: 'classes' | 'items' = 'classes') {
  const converted = structuredClone(automation) as { rules: Rule[] };
  const c = emptyCharacter('Inline');
  c.mancer = { done: true };
  c.level = 5;
  c.hp.slots = 6; c.stress.slots = 6; c.hope.slots = 6; c.armorTrack.slots = 4;
  const value = structuredClone(converted) as unknown as Automation;
  if (category === 'items') c.inventory.push({ name: 'Charm', note: '', type: 'gear', qty: 2, automation: value });
  else c.features.push({ source: 'Test', name: 'Charm', text: '', automation: value });
  setup(c);
  syncAutomationState(c);
  syncDerived(c);
  return { v2: c, converted };
}

describe('rest benefit gates hide the benefit and leave its steps alone', () => {
  const effect = (name: string) => (c: CharacterSheet) => {
    c.effects.push({ id: `e-${name}`, key: name, name, kind: 'buff', stacking: 'replaceKey', until: 'manual', text: 'x', source: 'Test' } as never);
  };
  const feature = (name: string) => (c: CharacterSheet) => { c.features.push({ source: 'Test', name, text: '' }); };
  // Each gate's benefit gains 1 Hope (a `charge` resource of 0-2 beside the resource gates), behind a leading require step.
  const cases: Array<{ gate: keyof typeof FIXTURES.gates; met: (c: CharacterSheet) => void; unmet: (c: CharacterSheet) => void }> = [
    { gate: 'requiresEffect', met: effect('Aura'), unmet: () => undefined },
    { gate: 'excludesEffect', met: () => undefined, unmet: effect('Aura') },
    { gate: 'requiresFeature', met: feature('Gift'), unmet: () => undefined },
    { gate: 'excludesFeature', met: () => undefined, unmet: feature('Gift') },
    { gate: 'requiresZeroHope', met: c => { c.hope.on = 0; }, unmet: c => { c.hope.on = 2; } },
    { gate: 'minimumHope', met: c => { c.hope.on = 3; }, unmet: c => { c.hope.on = 2; } },
    { gate: 'requiresResource', met: c => { c.resources = { charge: 1 }; }, unmet: c => { c.resources = { charge: 0 }; } },
    { gate: 'resourceEmpty', met: c => { c.resources = { charge: 0 }; }, unmet: c => { c.resources = { charge: 1 }; } },
  ];
  for (const item of cases) it(`offers a benefit with ${item.gate} exactly when the gate is met`, () => {
    for (const [state, met] of [[item.met, true], [item.unmet, false]] as const) for (const kind of ['short', 'long'] as const) {
      const automation = FIXTURES.gates[item.gate];
      const { v2, converted } = inline(automation, c => { c.hope.on = 1; state(c); });
      expect(converted.rules.some(rule => rule.steps[0]?.type === 'require'), 'a leading require step').toBe(true);
      expect(labelsOf(v2, kind)).toEqual(met ? ['Charm: B'] : []);
      const hope = v2.hope.on;
      const r2 = resolveRest(v2, kind, [], {}, dice(2));
      expect(r2.lines).toEqual(met ? ['Charm: B: gained 1 Hope'] : []);
      expect(v2.hope.on).toBe(hope + (met ? 1 : 0));
    }
    // The unmet state hides the switch; the met state offers it.
    const automation = FIXTURES.gates[item.gate];
    expect(labelsOf(inline(automation, c => { c.hope.on = 1; item.met(c); }).v2, 'short')).toHaveLength(1);
    expect(labelsOf(inline(automation, c => { c.hope.on = 1; item.unmet(c); }).v2, 'short')).toHaveLength(0);
  });
});

describe('rest benefits that consume their item or need a minimum Hope', () => {
  it('runs a consuming benefit on a hand-built item, down to the last one', () => {
    const automation = FIXTURES.consumingBenefit;
    const { v2 } = inline(automation, c => { c.hope.on = 0; c.inventory[0].qty = 1; }, 'items');
    const r2 = resolveRest(v2, 'short', [], {}, dice(2));
    expect(r2.lines).toEqual(['Charm: B: gained 1 Hope']);
    expect(v2.hope.on).toBe(1);
    expect(v2.inventory[0].qty).toBe(0);
    // Used up, the benefit is no longer offered (only an item still held lists it).
    expect(labelsOf(v2, 'short')).toEqual([]);
  });

  it('skips a minHope benefit with a report and without its cost or item when the Hope as the rest started is short', () => {
    // A long-rest benefit that needs 4 Hope, costs 1 Hope, consumes the item and clears all Stress.
    const automation = FIXTURES.minHopeBenefit;
    for (const hope of [6, 4, 3]) {
      const { v2 } = inline(automation, c => { c.hope.on = hope; c.stress.on = 3; }, 'items');
      const r2 = resolveRest(v2, 'long', [{ move: '' }, { move: '' }], {}, dice(2));
      expect(v2.inventory[0].qty).toBe(hope >= 4 ? 1 : 2);
      expect(v2.hope.on).toBe(hope >= 4 ? hope - 1 : hope);
      expect(v2.stress.on).toBe(hope >= 4 ? 0 : 3);
      expect(r2.lines).toHaveLength(1);
      if (hope < 4) expect(r2.lines.join('\n')).toContain('requires 4 Hope; skipped.');
    }
  });
});

describe('rest move modifiers (RD2) convert to automatic rest.move rules', () => {
  it('applies the bonus only to a move aimed at an ally and not otherwise, in the rest that names it', () => {
    // A +2 bonus to Tend to Wounds aimed at an ally in a short rest.
    const automation = FIXTURES.allyTendBonus;
    for (const [kind, ally] of [['short', true], ['short', false], ['long', true]] as Array<[RestKind, boolean]>) {
      const { v2 } = inline(automation, c => { c.hp.on = 4; });
      const moves = kind === 'short' ? [TEND] : ['Tend to All Wounds (clear all HP)'];
      const r2 = resolveRest(v2, kind, picksFor(v2, kind, moves, {}, [ally]), {}, dice(2));
      expect(r2.lines.join('\n').includes('+2 Charm')).toBe(kind === 'short' && ally);    }
  });

  it('keeps the other rest-move benefits of v1\'s order: modifier, then the move\'s own benefits', () => {
    // Clear Stress: a modifier gains 1 Hope, a benefit of the move clears 1 HP.
    const { v2 } = inline(FIXTURES.stressModifierAndBenefit, c => { c.hope.on = 1; c.hp.on = 3; c.stress.on = 4; });
    const r2 = resolveRest(v2, 'short', picksFor(v2, 'short', [STRESS], {}), {}, dice(2));
    expect({ lines: r2.lines, state: state(v2) }).toMatchSnapshot();
  });
});

describe('the rest-coupled class and domain entries', () => {
  it('releases the Safe Haven, Recovery and Armorer entries as v2', () => {
    for (const id of ['safe-haven', 'recovery', 'armorer'])
      expect(hasRules(lookup(liveFiles, { slot: 'card', category: 'domain-cards', id } as Pick).automation), id).toBe(true);
  });
});
