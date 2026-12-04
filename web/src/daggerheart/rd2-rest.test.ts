import { describe, expect, it } from 'vitest';
import { compactAutomation, convertV1Automation } from '../automation-v2/convert-v1';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived, type RestKind } from './engine';
import { resolveRest, restPassives, restSlots } from './rest';
import { syncAutomationState } from './automation-state';
import { dice, isV2, liveFiles, lookup, optionsFor, picksFor, sheets, state, v1Files, type Pick } from './rest-parity-support';
import type { Automation } from '../automation-v2/v1-types';

// Task RD2: the rest benefit gates and item use (`consumeItem`, `minHope`, the requirement fields) and the move modifiers. Every
// maintained entry RD2 made live was compared with its v1 original; since v1 rest automation is retired (task M2) the live side alone
// is rested and its dialog, report lines and sheet are pinned by snapshot (recorded from the v2 results the parity tests had matched
// against v1). The gate fields are checked on hand-built converted sources, each in the state that meets it and the state that does
// not, and the fields that keep a named blocker reject with their code.

/** Rests the live (v2) sheet with the picks and dice and returns what the v1 parity compared. */
function compare(picks: Pick[], kind: RestKind, moves: string[], options: { switches?: Record<string, boolean>; faces?: number[];
  allies?: boolean[]; setup?: (c: CharacterSheet) => void } = {}) {
  const v2 = sheets(picks, options.setup).v2;
  for (const pick of picks) expect(isV2(lookup(liveFiles, pick).automation), pick.id).toBe(true);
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
      const { v2 } = sheets([stability], wounded);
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
    const { v2: before } = sheets([sap], wounded);
    expect(labelsOf(before, 'short')).toEqual([]);
    const [label] = labelsOf(before, 'long');
    const { v2 } = compare([sap], 'long', ['', ''], { setup: wounded, switches: { [label]: true } });
    expect(v2.stress.on).toBe(0);
    expect(v2.inventory.find(item => item.name === 'Sleeping Sap')!.qty).toBe(1);
    compare([sap], 'long', ['', ''], { setup: wounded });
    compare([sap], 'short', ['', ''], { setup: wounded });
  });

  it('Sweet Moss clears 1d10 HP or Stress and uses up one moss per switch', () => {
    const { v2: fresh } = sheets([moss], wounded);
    for (const kind of ['short', 'long'] as const) {
      const labels = labelsOf(fresh, kind);
      expect(labels).toHaveLength(2);
      for (const switches of [{}, { [labels[0]]: true }, { [labels[1]]: true }, { [labels[0]]: true, [labels[1]]: true }]) {
        const { r2 } = compare([moss], kind, ['', ''], { setup: wounded, switches, faces: [4, 7, 2] });
        // The die of a clearing roll carries the track it clears (the rest card shows the recovery), as v1's does.
        for (const die of r2.dice ?? []) expect(die.resource).toBeDefined();
      }
    }
    // Both switches use two moss; one moss cannot pay for two, as in v1 (the rest fails and changes nothing).
    const { v2: c } = sheets([moss], c => { wounded(c); c.inventory[0].qty = 1; });
    const o = optionsFor(c, 'short', Object.fromEntries(labelsOf(c, 'short').map(label => [label, true])));
    const before = structuredClone(c);
    expect(() => resolveRest(c, 'short', [], o, dice(3))).toThrow();
    expect(state(c)).toEqual(state(before));
  });

  it('Pipeweed adds its bonus to Clear Stress and uses up the pipeweed only with that move, with no line of its own', () => {
    const { v2: fresh } = sheets([pipeweed], wounded);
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
    const { v2: fresh } = sheets([locket], wounded);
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

  it('offers the switch at 0 Hope (where v1 hid it) and reports the skip (accepted)', () => {
    const { v2 } = sheets([locket], c => { wounded(c); c.hope.on = 0; });
    const [label] = labelsOf(v2, 'long');
    const result = resolveRest(v2, 'long', [], optionsFor(v2, 'long', { [label]: true }), dice(2));
    expect(result.lines.join('\n')).toContain('requires 6 Hope; skipped.');
    expect(v2.hope.on).toBe(0);
  });

  it('is the conversion of its v1 original, whose zero-Hope action and Imbued resource convert with it', () => {
    const v1 = lookup(v1Files, locket);
    const live = lookup(liveFiles, locket);
    expect(live.automation).toEqual(compactAutomation(convertV1Automation(v1.automation, 'items', '/automation', new Map(), 'Hopekeeper Locket')));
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
    // The modifier's line names the source and "Rest move benefit", as v1's.
    const { r2 } = compare([soothing], 'short', [TEND, ''], { setup: wounded, allies: [true] });
    expect(r2.lines).toContain('Soothing Speech: Rest move benefit: cleared 2 HP');
  });
});

/** A feature source holding the conversion of v1 `automation`, and the sheet resting with it. */
function inline(automation: Automation, setup: (c: CharacterSheet) => void = () => undefined, category: 'classes' | 'items' = 'classes') {
  const converted = convertV1Automation(automation, category, '/automation', new Map());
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

const benefit = (extra: Record<string, unknown>) => ({ rest: { passives: [{ id: 'b', label: 'B', defaultOn: true,
  steps: [{ op: 'gain', resource: 'hope', amount: 1 }], ...extra }] } }) as Automation;

describe('rest benefit gates (RD2) hide the benefit like v1 and leave its steps alone', () => {
  const effect = (name: string) => (c: CharacterSheet) => {
    c.effects.push({ id: `e-${name}`, key: name, name, kind: 'buff', stacking: 'replaceKey', until: 'manual', text: 'x', source: 'Test' } as never);
  };
  const feature = (name: string) => (c: CharacterSheet) => { c.features.push({ source: 'Test', name, text: '' }); };
  const cases: Array<{ gate: Record<string, unknown>; met: (c: CharacterSheet) => void; unmet: (c: CharacterSheet) => void;
    automation?: Record<string, unknown> }> = [
    { gate: { requiresEffect: 'Aura' }, met: effect('Aura'), unmet: () => undefined },
    { gate: { excludesEffect: 'Aura' }, met: () => undefined, unmet: effect('Aura') },
    { gate: { requiresFeature: 'Gift' }, met: feature('Gift'), unmet: () => undefined },
    { gate: { excludesFeature: 'Gift' }, met: () => undefined, unmet: feature('Gift') },
    { gate: { requiresZeroHope: true }, met: c => { c.hope.on = 0; }, unmet: c => { c.hope.on = 2; } },
    { gate: { minimumHope: 3 }, met: c => { c.hope.on = 3; }, unmet: c => { c.hope.on = 2; } },
    { gate: { requiresResource: 'charge' }, met: c => { c.resources = { charge: 1 }; }, unmet: c => { c.resources = { charge: 0 }; },
      automation: { resources: [{ id: 'charge', label: 'Charge', initial: 0, max: 2 }] } },
    { gate: { resourceEmpty: 'charge' }, met: c => { c.resources = { charge: 0 }; }, unmet: c => { c.resources = { charge: 1 }; },
      automation: { resources: [{ id: 'charge', label: 'Charge', initial: 0, max: 2 }] } },
  ];
  for (const item of cases) it(`offers a benefit with ${Object.keys(item.gate)[0]} exactly when v1 does`, () => {
    for (const [state, met] of [[item.met, true], [item.unmet, false]] as const) for (const kind of ['short', 'long'] as const) {
      const automation = { ...item.automation, ...benefit(item.gate) } as Automation;
      const { v2, converted } = inline(automation, c => { c.hope.on = 1; state(c); });
      expect(converted.rules.some(rule => rule.steps[0]?.type === 'require'), 'a leading require step').toBe(true);
      expect(labelsOf(v2, kind)).toEqual(met ? ['Charm: B'] : []);
      const hope = v2.hope.on;
      const r2 = resolveRest(v2, kind, [], {}, dice(2));
      expect(r2.lines).toEqual(met ? ['Charm: B: gained 1 Hope'] : []);
      expect(v2.hope.on).toBe(hope + (met ? 1 : 0));
    }
    // The unmet state hides the switch; the met state offers it.
    const automation = { ...item.automation, ...benefit(item.gate) } as Automation;
    expect(labelsOf(inline(automation, c => { c.hope.on = 1; item.met(c); }).v2, 'short')).toHaveLength(1);
    expect(labelsOf(inline(automation, c => { c.hope.on = 1; item.unmet(c); }).v2, 'short')).toHaveLength(0);
  });

  it('reads requiresFeature through hasFeature (v1\'s blocker), not through the sheet button\'s own feature list', () => {
    const { converted } = inline(benefit({ requiresFeature: 'Gift' }));
    const rule = converted.rules.find(item => item.id === 'rest-b')!;
    expect(rule.steps[0]).toMatchObject({ type: 'require', when: { expr: 'hasFeature("Gift")' }, unavailable: 'Required feature is not available' });
    expect(rule.condition).toBeUndefined();
  });

  it('orders the gates like v1\'s actionBlocker and puts them before the benefit\'s cost and steps', () => {
    const { converted } = inline(benefit({ requiresEffect: 'Aura', requiresZeroHope: true, minimumHope: 1, loadoutDomain: { domain: 'Codex', min: 1 },
      cost: { stress: 1 } }));
    const rule = converted.rules.find(item => item.id === 'rest-b')!;
    expect(rule.steps.map(step => step.type)).toEqual(['require', 'require', 'require', 'require', 'spend', 'change']);
    expect(rule.steps.slice(0, 4).map(step => (step as { unavailable: string }).unavailable)).toEqual([
      'Requires more matching domain cards in the active loadout', 'Requires zero Hope', 'Not enough Hope', 'Required effect is not active']);
  });

  it('drops the source use with usesSource false and ignores keepItem, as v1 does', () => {
    const uses = { uses: { max: 1, per: 'rest' } };
    expect(inline({ ...uses, ...benefit({}) } as Automation).converted.rules.find(rule => rule.id === 'rest-b')!.steps.some(step => step.type === 'use')).toBe(true);
    expect(inline({ ...uses, ...benefit({ usesSource: false }) } as Automation).converted.rules.find(rule => rule.id === 'rest-b')!.steps.some(step => step.type === 'use')).toBe(false);
    // A benefit of a consumable never consumes it by itself, keepItem or not (v1's rest consumes only through consumeItem).
    for (const keepItem of [{}, { keepItem: true }, { keepItem: false }]) {
      const converted = convertV1Automation(benefit(keepItem), 'consumables', '/automation', new Map());
      expect(converted.rules.find(rule => rule.id === 'rest-b')!.steps.map(step => step.type)).toEqual(['change']);
    }
  });
});

describe('rest benefit consumeItem and minHope (RD2) place their steps like v1 applies them', () => {
  it('consumes after the benefit\'s own steps, in every benefit v1 consumes for, and only for those', () => {
    const converted = (extra: Record<string, unknown>) => convertV1Automation(
      { rest: { passives: [{ id: 'b', label: 'B', defaultOn: false, consumeItem: true, ...extra }] } } as Automation, 'items', '/automation', new Map()).rules[0];
    expect(converted({ extraMoves: 1 }).trigger).toMatchObject({ event: 'rest.started' });
    expect(converted({ extraMoves: 1 }).steps.map(step => step.type)).toEqual(['restConfig', 'consumeItem']);
    expect(converted({ move: 'stress', bonus: 1 }).steps.map(step => step.type)).toEqual(['restConfig', 'consumeItem']);
    expect(converted({ steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }).steps.map(step => step.type)).toEqual(['change', 'consumeItem']);
    expect(() => converted({ condition: 'noRecovery' })).toThrow(/noRecovery or reroll/);
    expect(() => converted({ reroll: true })).toThrow(/noRecovery or reroll/);
    expect(() => convertV1Automation({ rest: { passives: [{ id: 'b', label: 'B', defaultOn: false, consumeItem: true }] } } as Automation,
      'classes', '/automation', new Map())).toThrow(/inventory source/);
  });

  it('runs a v2 consuming benefit against v1\'s on a hand-built item, down to the last one', () => {
    const automation = { rest: { passives: [{ id: 'b', label: 'B', defaultOn: true, consumeItem: true, steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }] } } as Automation;
    const { v2 } = inline(automation, c => { c.hope.on = 0; c.inventory[0].qty = 1; }, 'items');
    const r2 = resolveRest(v2, 'short', [], {}, dice(2));
    expect(r2.lines).toEqual(['Charm: B: gained 1 Hope']);
    expect(v2.hope.on).toBe(1);
    expect(v2.inventory[0].qty).toBe(0);
    // Used up, the benefit is no longer offered (v1 lists only an item still held).
    expect(labelsOf(v2, 'short')).toEqual([]);
  });

  it('skips a minHope benefit with a report and without its cost or item when the Hope as the rest started is short', () => {
    const automation = { rest: { passives: [{ id: 'b', label: 'B', defaultOn: true, rest: 'long', minHope: 4, consumeItem: true, cost: { hope: 1 },
      steps: [{ op: 'clear', resource: 'stress', amount: 'all' }] }] } } as Automation;
    for (const hope of [6, 4, 3]) {
      const { v2 } = inline(automation, c => { c.hope.on = hope; c.stress.on = 3; }, 'items');
      const r2 = resolveRest(v2, 'long', [{ move: '' }, { move: '' }], {}, dice(2));
      expect(v2.inventory[0].qty).toBe(hope >= 4 ? 1 : 2);
      expect(v2.hope.on).toBe(hope >= 4 ? hope - 1 : hope);
      expect(v2.stress.on).toBe(hope >= 4 ? 0 : 3);
      expect(r2.lines).toHaveLength(1);
      if (hope < 4) expect(r2.lines.join('\n')).toContain('requires 4 Hope; skipped.');
    }
    // minHope is read only where v1 reads it.
    for (const extra of [{ extraMoves: 1 }, { move: 'stress' }, { reroll: true }, { condition: 'noRecovery' }])
      expect(() => convertV1Automation({ rest: { passives: [{ id: 'b', label: 'B', defaultOn: true, minHope: 3, ...extra }] } } as Automation,
        'classes', '/automation', new Map())).toThrow(/minHope/);
  });
});

describe('rest move modifiers (RD2) convert to automatic rest.move rules', () => {
  const convert = (modifiers: unknown[], category: 'classes' | 'domain-cards' = 'domain-cards') =>
    convertV1Automation({ rest: { modifiers } } as Automation, category, '/automation', new Map());

  it('names the move, the rest and the bonus and gates an ally modifier on event.rest.ally', () => {
    const [rule] = convert([{ move: 'tend', rest: 'short', target: 'ally', bonus: 1, steps: [{ op: 'clear', resource: 'hp', amount: 2 }] }]).rules;
    expect(rule).toMatchObject({ id: 'rest-modifier-0', label: 'Rest move benefit', trigger: { type: 'event', event: 'rest.move', activation: 'automatic' },
      condition: { expr: 'event.rest.ally' } });
    expect(rule.steps[0]).toEqual({ type: 'restConfig', move: 'tend', rest: 'short', bonus: 1 });
    const [plain] = convert([{ move: 'stress', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }, { move: 'repair', bonus: 2 }]).rules;
    expect(plain.condition).toBeUndefined();
    expect(convert([{ move: 'stress', steps: [] }, { move: 'repair', bonus: 2 }]).rules.map(rule => rule.id)).toEqual(['rest-modifier-0', 'rest-modifier-1']);
  });

  it('refuses what v1\'s host does or prints and v2 cannot (named blockers)', () => {
    // Task Z2: an ally repair converts (cross-actor rest operations), but not beside fields v1's browser gates differently.
    expect(() => convert([{ move: 'repair', repairAllies: 1, target: 'ally' }])).toThrow(/target/);
    expect(() => convert([{ move: 'repair', repairAllies: 1.5 }])).toThrow(/repairAllies/);
    expect(() => convert([{ move: 'tend', bonus: 1, note: 'Hello.' }])).toThrow(/note/);
    expect(() => convert([{ move: 'tend' }])).toThrow(/nothing/);
    expect(() => convert([{ move: 'tend', target: 'self', bonus: 1 }])).toThrow(/ally/);
    expect(() => convert([{ move: 'tend', rest: 'both', bonus: 1 }])).toThrow(/short/);
    expect(() => convert([{ move: 'tend', bonus: 1000 }])).toThrow(/bonus/);
    expect(() => convert([{ move: 'tend', bonus: 1, extra: true }])).toThrow(/extra/);
  });

  it('applies the bonus only to a move aimed at an ally and not otherwise, in the rest that names it', () => {
    const automation = { rest: { modifiers: [{ move: 'tend', rest: 'short', target: 'ally', bonus: 2 }] } } as Automation;
    for (const [kind, ally] of [['short', true], ['short', false], ['long', true]] as Array<[RestKind, boolean]>) {
      const { v2 } = inline(automation, c => { c.hp.on = 4; });
      const moves = kind === 'short' ? [TEND] : ['Tend to All Wounds (clear all HP)'];
      const r2 = resolveRest(v2, kind, picksFor(v2, kind, moves, {}, [ally]), {}, dice(2));
      expect(r2.lines.join('\n').includes('+2 Charm')).toBe(kind === 'short' && ally);    }
  });

  it('keeps the other rest-move benefits of v1\'s order: modifier, then the move\'s own benefits', () => {
    const { v2 } = inline({ rest: {
      modifiers: [{ move: 'stress', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }],
      passives: [{ id: 'b', label: 'B', defaultOn: true, move: 'stress', steps: [{ op: 'clear', resource: 'hp', amount: 1 }] }] } } as Automation,
    c => { c.hope.on = 1; c.hp.on = 3; c.stress.on = 4; });
    const r2 = resolveRest(v2, 'short', picksFor(v2, 'short', [STRESS], {}), {}, dice(2));
    expect({ lines: r2.lines, state: state(v2) }).toMatchSnapshot();
  });
});

describe('rest benefit fields with a named blocker or no v1 behavior (RD2)', () => {
  const convert = (extra: Record<string, unknown>, category: 'classes' | 'items' = 'classes') =>
    convertV1Automation({ rest: { passives: [{ id: 'b', label: 'B', defaultOn: false, steps: [{ op: 'gain', resource: 'hope', amount: 1 }], ...extra }] } } as Automation,
      category, '/automation', new Map());

  it('converts chooseAlly and castBeforeRest only as v1\'s host and dialog read them (task Z2)', () => {
    // An ally benefit is a short-rest one of v1's host; a cast needs the effect v1's dialog requires afterwards.
    expect(() => convert({ chooseAlly: true })).toThrow(/long rest/);
    expect(() => convert({ chooseAlly: true, rest: 'short', uses: { max: 1, per: 'rest' } })).toThrow(/uses/);
    expect(() => convert({ castBeforeRest: 'use' })).toThrow(/steps|excludesEffect/);
    expect(() => convert({ chooseAlly: false })).not.toThrow();
    expect(() => convert({ hostOwned: true })).toThrow(/hostOwned/);
  });

  it('rejects the weapon range fields, which neither v1\'s rest nor its blocker reads', () => {
    expect(() => convert({ weaponRange: 'melee' })).toThrow(/weaponRange/);
    expect(() => convert({ weaponRanges: ['melee'] })).toThrow(/weaponRanges/);
  });

  it('releases the Safe Haven, Recovery and Armorer entries as v2 (task Z2)', () => {
    for (const id of ['safe-haven', 'recovery', 'armorer'])
      expect(isV2(lookup(liveFiles, { slot: 'card', category: 'domain-cards', id } as Pick).automation), id).toBe(true);
  });
});
