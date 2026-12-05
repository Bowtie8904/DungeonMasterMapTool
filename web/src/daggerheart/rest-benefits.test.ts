import { describe, expect, it } from 'vitest';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived, type RestKind } from './engine';
import { resolveRest, restPassives, restSlots } from './rest';
import { syncAutomationState } from './automation-state';
import { sharedText } from './text-catalog';
import { trackCountText } from './texts';
import { dice, lookup, catalogFiles, nameOf, optionsFor, picksFor, restAllyContext, ruleLabel, ruleLine, sheet, state, trackChange, type Pick } from '../test-support/rest';
import type { Automation, Rule } from '../automation/schema';
import FIXTURES from '../test-support/fixtures/daggerheart/rest-benefits.json';

// Rest benefit gates and item use (a consumed item, a minimum Hope, the requirement steps) and the move modifiers, on test
// catalog entries (one per mechanism) and on hand-built automation sources, each in the state that meets it and the state that
// does not.

const POTION = { slot: 'consumable', category: 'consumables', id: 'test-extra-move-potion' } as const;
const SAP = { slot: 'consumable', category: 'consumables', id: 'test-long-rest-sap' } as const;
const MOSS = { slot: 'consumable', category: 'consumables', id: 'test-rest-roll-moss' } as const;
const WEED = { slot: 'consumable', category: 'consumables', id: 'test-stress-bonus-weed' } as const;
const LOCKET = { slot: 'item', category: 'items', id: 'test-hope-locket' } as const;
const TEND_BONUS = { slot: 'card', category: 'domain-cards', id: 'test-ally-tend-bonus-card' } as const;

const wounded = (c: CharacterSheet) => { c.hp.on = 4; c.stress.on = 5; c.armorTrack.on = 2; c.hope.on = 3; };
const qty = (c: CharacterSheet, pick: Pick) => c.inventory.find(item => item.name === nameOf(pick))!.qty;
/** The switch labels of a sheet in a rest of `kind`. */
const labelsOf = (c: CharacterSheet, kind: RestKind) => restPassives(c, kind).map(item => item.label);
/** The rest line of a hand-built `Charm` source's rule `B` that gained 1 Hope. */
const CHARM_HOPE = () => ruleLine('Charm', 'B', trackChange('gain', 1, 'hope'));

describe('consumable rest benefits', () => {
  it('an extra-move benefit adds a slot when switched on and uses up the item, in either rest', () => {
    for (const kind of ['short', 'long'] as const) {
      const off = sheet([POTION], wounded);
      expect(restPassives(off, kind)).toEqual([expect.objectContaining({ defaultOn: false })]);
      const [label] = labelsOf(off, kind);
      expect(restSlots(off, kind)).toHaveLength(2);
      expect(resolveRest(off, kind, [], {}, dice(3)).lines).toEqual([]);
      expect(qty(off, POTION)).toBe(2);
      const on = sheet([POTION], wounded);
      const o = optionsFor(on, kind, { [label]: true });
      expect(restSlots(on, kind, o).map(slot => slot.label)).toEqual([sharedText('rest.slot.move', { number: 1 }), sharedText('rest.slot.move', { number: 2 }),
        sharedText('rest.slot.extra', { source: nameOf(POTION) })]);
      const r = resolveRest(on, kind, picksFor(on, kind, ['prepare', '', kind === 'short' ? 'tend' : 'tend-all'], o), o, dice(3));
      expect(qty(on, POTION)).toBe(1);
      // The rest.started benefit reports first (it only consumed the item), then the two moves.
      expect(r.lines).toHaveLength(3);
      expect(r.lines[0]).toBe(ruleLine(nameOf(POTION), ruleLabel(POTION, 'rest-drink')));
    }
  });

  it('a long-rest-only benefit clears all Stress and is used up', () => {
    const before = sheet([SAP], wounded);
    expect(labelsOf(before, 'short')).toEqual([]);
    const [label] = labelsOf(before, 'long');
    const off = sheet([SAP], wounded);
    resolveRest(off, 'long', [], {}, dice(3));
    expect([off.stress.on, qty(off, SAP)]).toEqual([5, 2]);
    const on = sheet([SAP], wounded);
    const r = resolveRest(on, 'long', [], optionsFor(on, 'long', { [label]: true }), dice(3));
    expect([on.stress.on, qty(on, SAP)]).toEqual([0, 1]);
    expect(r.lines).toEqual([ruleLine(nameOf(SAP), ruleLabel(SAP, 'rest-sleep'), trackChange('clear', 5, 'stress'))]);
  });

  it('two rolled benefits of one item each use up one, clearing their die from the track they name', () => {
    const fresh = sheet([MOSS], wounded);
    for (const kind of ['short', 'long'] as const) {
      const [hp, stress] = labelsOf(fresh, kind);
      expect(labelsOf(fresh, kind)).toHaveLength(2);
      for (const switches of [{}, { [hp]: true }, { [stress]: true }, { [hp]: true, [stress]: true }]) {
        const c = sheet([MOSS], wounded);
        const r = resolveRest(c, kind, [], optionsFor(c, kind, switches), dice(3));
        const on = Object.keys(switches).length;
        expect(qty(c, MOSS)).toBe(2 - on);
        // The die of a clearing roll carries the track it clears (the rest card shows the recovery).
        expect(r.dice!.map(die => die.resource)).toEqual([...switches[hp] ? ['hp'] : [], ...switches[stress] ? ['stress'] : []]);
        expect([c.hp.on, c.stress.on]).toEqual([switches[hp] ? 1 : 4, switches[stress] ? 2 : 5]);
      }
    }
    // Both switches use two; one item cannot pay for two (the rest fails and changes nothing).
    const c = sheet([MOSS], c => { wounded(c); c.inventory[0].qty = 1; });
    const o = optionsFor(c, 'short', Object.fromEntries(labelsOf(c, 'short').map(label => [label, true])));
    const before = structuredClone(c);
    expect(() => resolveRest(c, 'short', [], o, dice(3))).toThrow(`${nameOf(MOSS)}: ${sharedText('blocked.noneLeft')}`);
    expect(state(c)).toEqual(state(before));
  });

  it('a move bonus benefit adds its bonus to its move and uses up the item only with that move, with no line of its own', () => {
    const fresh = sheet([WEED], wounded);
    const [label] = labelsOf(fresh, 'short');
    expect(labelsOf(fresh, 'long')).toEqual([]);
    const c = sheet([WEED], wounded);
    const o = optionsFor(c, 'short', { [label]: true });
    const r = resolveRest(c, 'short', picksFor(c, 'short', ['stress'], o), o, dice(1));
    expect(qty(c, WEED)).toBe(1);
    expect(r.lines).toHaveLength(1);
    expect(r.lines[0]).toContain(sharedText('rest.line.bonus', { amount: 1, sources: nameOf(WEED) }));
    expect(c.stress.on).toBe(3);
    // Another move leaves the item alone.
    const other = sheet([WEED], wounded);
    resolveRest(other, 'short', picksFor(other, 'short', ['tend'], o), o, dice(1));
    expect(qty(other, WEED)).toBe(2);
    // Switched off, the move gets no bonus.
    const off = sheet([WEED], wounded);
    const plain = resolveRest(off, 'short', picksFor(off, 'short', ['stress']), {}, dice(1));
    expect(plain.lines[0]).not.toContain(nameOf(WEED));
    expect([off.stress.on, qty(off, WEED)]).toEqual([4, 2]);
  });
});

describe('a long-rest benefit branching on the Hope the rest started with', () => {
  const skipped = () => {
    const rule = (lookup(catalogFiles, LOCKET).automation as unknown as { rules: Rule[] }).rules.find(item => item.id === 'rest-imbue')!;
    const branch = rule.steps.find(step => step.type === 'branch') as Extract<Rule['steps'][number], { type: 'branch' }>;
    return ruleLine(nameOf(LOCKET), ruleLabel(LOCKET, 'rest-imbue'), (branch.else![0] as { text: string }).text);
  };

  it('charges in a long rest only with the Hope the rest started with', () => {
    const fresh = sheet([LOCKET], wounded);
    expect(labelsOf(fresh, 'short')).toEqual([]);
    const [label] = labelsOf(fresh, 'long');
    for (const hope of [6, 4, 1]) {
      const c = sheet([LOCKET], c => { wounded(c); c.hope.on = hope; });
      const r = resolveRest(c, 'long', [], optionsFor(c, 'long', { [label]: true }), dice(3));
      expect(c.hope.on).toBe(hope >= 6 ? 5 : hope);
      expect(c.resources?.test_locket ?? 0).toBe(hope >= 6 ? 1 : 0);
      // Charged: the Hope it spent and the charge it gained (the resource's label); otherwise the skip it reports.
      expect(r.lines).toEqual([hope >= 6 ? ruleLine(nameOf(LOCKET), ruleLabel(LOCKET, 'rest-imbue'), sharedText('report.spent', { cost: trackCountText('hope', 1) }),
        sharedText('report.gain', { amount: 1, resource: 'Test Charged' })) : skipped()]);
      // Switched off, nothing happens.
      const off = sheet([LOCKET], c => { wounded(c); c.hope.on = hope; });
      expect(resolveRest(off, 'long', [], {}, dice(3)).lines).toEqual([]);
      expect(off.hope.on).toBe(hope);
    }
    // The Hope the rest started with counts, not the Hope its moves gain (Prepare gains one before the benefit applies).
    const c = sheet([LOCKET], c => { wounded(c); c.hope.on = 5; });
    const r = resolveRest(c, 'long', picksFor(c, 'long', ['prepare']), optionsFor(c, 'long', { [label]: true }), dice(3));
    expect(c.hope.on).toBe(6);
    expect(r.lines).toContain(skipped());
  });

  it('offers the switch at 0 Hope and reports the skip', () => {
    const c = sheet([LOCKET], c => { wounded(c); c.hope.on = 0; });
    const [label] = labelsOf(c, 'long');
    const result = resolveRest(c, 'long', [], optionsFor(c, 'long', { [label]: true }), dice(2));
    expect(result.lines).toEqual([skipped()]);
    expect(c.hope.on).toBe(0);
  });
});

describe('a move modifier with a condition and steps of its own', () => {
  it('adds its bonus and runs its steps only for its move aimed at an ally, in the rest it names', () => {
    const label = ruleLabel(TEND_BONUS, 'rest-modifier-0');
    const own = ruleLine(nameOf(TEND_BONUS), label, trackChange('clear', 2, 'hp'));
    const ally = sheet([TEND_BONUS], wounded);
    const r = resolveRest(ally, 'short', picksFor(ally, 'short', ['tend'], {}, [true]), {}, dice(2), restAllyContext());
    expect(r.lines[0]).toContain(sharedText('rest.line.bonus', { amount: 1, sources: nameOf(TEND_BONUS) }));
    expect(r.lines.slice(1)).toEqual([own]);
    expect(ally.hp.on).toBe(2);
    for (const [kind, moves, allies] of [['short', ['tend'], [false]], ['short', ['stress', 'tend'], [true, false]],
      ['long', ['tend-all'], [true]]] as Array<[RestKind, string[], boolean[]]>) {
      const c = sheet([TEND_BONUS], wounded);
      const other = resolveRest(c, kind, picksFor(c, kind, moves, {}, allies), {}, dice(2), restAllyContext());
      expect(other.lines.join('\n')).not.toContain(nameOf(TEND_BONUS));
      expect(other.lines).toHaveLength(moves.length);
    }
  });
});

/** A feature (or, for `items`, an inventory item) holding a copy of the hand-built `automation`, and the sheet resting with it. */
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
      expect(r2.lines).toEqual(met ? [CHARM_HOPE()] : []);
      expect(v2.hope.on).toBe(hope + (met ? 1 : 0));
    }
  });
});

describe('rest benefits that consume their item or need a minimum Hope', () => {
  it('runs a consuming benefit on a hand-built item, down to the last one', () => {
    const automation = FIXTURES.consumingBenefit;
    const { v2 } = inline(automation, c => { c.hope.on = 0; c.inventory[0].qty = 1; }, 'items');
    const r2 = resolveRest(v2, 'short', [], {}, dice(2));
    expect(r2.lines).toEqual([CHARM_HOPE()]);
    expect(v2.hope.on).toBe(1);
    expect(v2.inventory[0].qty).toBe(0);
    // Used up, the benefit is no longer offered (only an item still held lists it).
    expect(labelsOf(v2, 'short')).toEqual([]);
  });

  it('skips a minHope benefit with a report and without its cost or item when the Hope as the rest started is short', () => {
    // A long-rest benefit that needs 4 Hope, costs 1 Hope, consumes the item and clears all Stress.
    const automation = FIXTURES.minHopeBenefit;
    const skip = FIXTURES.minHopeBenefit.rules[0].steps[1].else![0].text!;
    for (const hope of [6, 4, 3]) {
      const { v2 } = inline(automation, c => { c.hope.on = hope; c.stress.on = 3; }, 'items');
      const r2 = resolveRest(v2, 'long', [{ move: '' }, { move: '' }], {}, dice(2));
      expect(v2.inventory[0].qty).toBe(hope >= 4 ? 1 : 2);
      expect(v2.hope.on).toBe(hope >= 4 ? hope - 1 : hope);
      expect(v2.stress.on).toBe(hope >= 4 ? 0 : 3);
      expect(r2.lines).toHaveLength(1);
      if (hope < 4) expect(r2.lines).toEqual([ruleLine('Charm', 'B', skip)]);
    }
  });
});

describe('rest move modifiers convert to automatic rest.move rules', () => {
  it('applies the bonus only to a move aimed at an ally and not otherwise, in the rest that names it', () => {
    // A +2 bonus to Tend to Wounds aimed at an ally in a short rest.
    const automation = FIXTURES.allyTendBonus;
    for (const [kind, ally] of [['short', true], ['short', false], ['long', true]] as Array<[RestKind, boolean]>) {
      const { v2 } = inline(automation, c => { c.hp.on = 4; });
      const r2 = resolveRest(v2, kind, picksFor(v2, kind, [kind === 'short' ? 'tend' : 'tend-all'], {}, [ally]), {}, dice(2), restAllyContext());
      expect(r2.lines.join('\n').includes(sharedText('rest.line.bonus', { amount: 2, sources: 'Charm' }))).toBe(kind === 'short' && ally);
    }
  });

  it('runs the automatic modifier, then the switched benefits of the move, after the move', () => {
    // Clear Stress: a modifier gains 1 Hope, a benefit of the move clears 1 HP.
    const { v2 } = inline(FIXTURES.stressModifierAndBenefit, c => { c.hope.on = 1; c.hp.on = 3; c.stress.on = 4; });
    const r2 = resolveRest(v2, 'short', picksFor(v2, 'short', ['stress'], {}), {}, dice(2));
    expect(r2.lines.slice(1)).toEqual([ruleLine('Charm', 'Rest move benefit', trackChange('gain', 1, 'hope')),
      ruleLine('Charm', 'B', trackChange('clear', 1, 'hp'))]);
    expect([v2.hope.on, v2.hp.on, v2.stress.on]).toEqual([2, 2, 2]);
  });
});
